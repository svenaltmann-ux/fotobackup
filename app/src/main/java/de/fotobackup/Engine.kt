package de.fotobackup

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.DocumentsContract
import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbFile
import jcifs.smb.SmbFileOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.net.InetSocketAddress
import java.net.Socket
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Properties

/** Ergebnis eines Laufs. notify = soll eine Benachrichtigung erscheinen? */
data class Outcome(val text: String, val notify: Boolean)

object Engine {

    data class Item(val uri: Uri, val name: String, val size: Long, val modified: Long)

    // ---------- Netz ----------

    private fun onWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /** Ist die Fritzbox (SMB-Port 445) erreichbar? Nur im Heimnetz der Fall. */
    private fun reachable(host: String): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, 445), 4000) }
        true
    } catch (e: Exception) {
        false
    }

    private fun smbCtx(p: Prefs): CIFSContext {
        val props = Properties()
        props.setProperty("jcifs.smb.client.minVersion", "SMB1")
        props.setProperty("jcifs.smb.client.maxVersion", "SMB311")
        props.setProperty("jcifs.smb.client.connTimeout", "10000")
        props.setProperty("jcifs.smb.client.responseTimeout", "30000")
        props.setProperty("jcifs.smb.client.soTimeout", "30000")
        val base = BaseContext(PropertyConfiguration(props))
        return base.withCredentials(NtlmPasswordAuthenticator(null, p.user, p.password))
    }

    private fun clean(s: String) = s.replace(Regex("[^A-Za-z0-9._-]"), "_")

    /** smb://host/<Zielordner>/<Name>/ */
    private fun baseUrl(p: Prefs): String {
        val parts = p.path.replace('\\', '/').split('/').filter { it.isNotBlank() }
        return "smb://${p.host.trim()}/" + parts.joinToString("/") + "/" + clean(p.name.trim()) + "/"
    }

    // ---------- Quelle: Bilder auf dem Handy ----------

    fun listItems(ctx: Context, tree: Uri, videos: Boolean, month: YearMonth): List<Item> {
        val zone = ZoneId.systemDefault()
        val from = month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val to = month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        val out = ArrayList<Item>()
        val stack = ArrayList<String>()
        stack.add(DocumentsContract.getTreeDocumentId(tree))
        while (stack.isNotEmpty()) {
            val docId = stack.removeAt(stack.size - 1)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            ctx.contentResolver.query(children, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (!name.startsWith(".")) stack.add(id) // z. B. .thumbnails auslassen
                        continue
                    }
                    val isImage = mime.startsWith("image/")
                    val isVideo = videos && mime.startsWith("video/")
                    if (!isImage && !isVideo) continue
                    val modified = c.getLong(4)
                    if (modified < from || modified >= to) continue
                    out.add(Item(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, c.getLong(3), modified))
                }
            }
        }
        return out
    }

    // ---------- Zeitplan ----------

    /** Welche Monate sind jetzt faellig? */
    private fun dueMonths(p: Prefs): List<YearMonth> {
        val today = LocalDate.now()
        val cur = YearMonth.from(today)
        val prev = cur.minusMonths(1)
        val done = p.completedMonth.takeIf { it.isNotEmpty() }?.let { YearMonth.parse(it) } ?: prev
        val due = sortedSetOf<YearMonth>()
        // letzter Tag im Monat: laufender Monat
        if (today.dayOfMonth == cur.lengthOfMonth()) due.add(cur)
        // Nachholen: verpasste Monate
        var m = done.plusMonths(1)
        while (!m.isAfter(prev)) {
            due.add(m)
            m = m.plusMonths(1)
        }
        // Am 1.: Vormonat nochmal kurz nachziehen (Bilder vom spaeten letzten Tag)
        if (today.dayOfMonth == 1) due.add(prev)
        return due.toList()
    }

    // ---------- Sicherung ----------

    suspend fun run(ctx: Context, manual: Boolean, onCopyStart: suspend () -> Unit): Outcome {
        val p = Prefs(ctx)
        if (!p.configured()) return Outcome("Nicht eingerichtet.", false)
        val months = if (manual) listOf(YearMonth.now()) else dueMonths(p)
        if (months.isEmpty()) return Outcome("", false)

        if (!onWifi(ctx)) {
            p.log("Kein WLAN, spaeter erneut.")
            return Outcome("Kein WLAN", false)
        }
        if (!reachable(p.host.trim())) {
            p.log("Fritzbox nicht erreichbar (nicht im Heimnetz?), spaeter erneut.")
            return Outcome("Fritzbox nicht erreichbar", false)
        }

        val sctx = smbCtx(p)
        var copiedTotal = 0
        var failedTotal = 0
        var foregroundStarted = false
        val summary = StringBuilder()

        for (month in months) {
            try {
                val items = listItems(ctx, Uri.parse(p.treeUri), p.videos, month)
                val folder = SmbFile(baseUrl(p) + "$month/", sctx)
                if (!folder.exists()) folder.mkdirs()
                val existing = HashMap<String, Long>()
                folder.listFiles()?.forEach { f -> existing[f.name.trimEnd('/')] = f.length() }

                // Was muss kopiert werden?
                val todo = ArrayList<Pair<Item, String>>()
                var skipped = 0
                for (img in items) {
                    val target = targetName(img, existing)
                    if (target == null) skipped++ else todo.add(img to target)
                }

                if (todo.isNotEmpty() && !foregroundStarted) {
                    foregroundStarted = true
                    onCopyStart()
                }

                var copied = 0
                var failed = 0
                for ((img, target) in todo) {
                    currentCoroutineContext().ensureActive()
                    try {
                        copyOne(ctx, img, baseUrl(p) + "$month/", target, sctx)
                        copied++
                    } catch (e: java.util.concurrent.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed++
                        p.log("Fehler bei ${img.name}: ${e.message}")
                    }
                }

                p.log("$month: $copied kopiert, $skipped schon vorhanden, $failed Fehler")
                summary.append("$month: $copied kopiert\n")
                copiedTotal += copied
                failedTotal += failed

                if (!manual && failed == 0) {
                    val done = p.completedMonth.takeIf { it.isNotEmpty() }?.let { YearMonth.parse(it) }
                    if (done == null || month.isAfter(done)) p.completedMonth = month.toString()
                }
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                failedTotal++
                p.log("Fehler ($month): ${e.message}")
                summary.append("$month: Fehler ${e.message}\n")
            }
        }

        val text = when {
            failedTotal > 0 -> "Sicherung unvollstaendig ($failedTotal Fehler). Wird erneut versucht."
            else -> "Foto-Sicherung fertig: $copiedTotal Dateien kopiert."
        }
        val notify = when {
            failedTotal > 0 -> {
                // Fehler hoechstens einmal pro Tag melden
                val today = LocalDate.now().toString()
                if (manual || p.lastErrorDay != today) {
                    p.lastErrorDay = today
                    true
                } else false
            }
            else -> copiedTotal > 0 || manual
        }
        return Outcome(text, notify)
    }

    /** Zielname auf dem Stick oder null, wenn die Datei schon (vollstaendig) dort liegt. */
    private fun targetName(img: Item, existing: Map<String, Long>): String? {
        val base = clean(img.name)
        val have = existing[base]
        if (have == null) return base
        if (have == img.size || img.size <= 0) return null
        // gleicher Name, andere Groesse: unter anderem Namen ablegen
        val dot = base.lastIndexOf('.')
        val alt = if (dot > 0) base.substring(0, dot) + "_" + img.size + base.substring(dot) else base + "_" + img.size
        val haveAlt = existing[alt]
        return if (haveAlt == null) alt else null
    }

    private fun copyOne(ctx: Context, img: Item, dirUrl: String, target: String, sctx: CIFSContext) {
        val part = SmbFile(dirUrl + target + ".part", sctx)
        val finalFile = SmbFile(dirUrl + target, sctx)
        val input = ctx.contentResolver.openInputStream(img.uri) ?: throw IllegalStateException("Datei nicht lesbar")
        input.use { inp ->
            SmbFileOutputStream(part).use { out -> inp.copyTo(out, 64 * 1024) }
        }
        if (img.size > 0 && part.length() != img.size) {
            part.delete()
            throw IllegalStateException("Groesse stimmt nicht")
        }
        if (finalFile.exists()) finalFile.delete()
        part.renameTo(finalFile)
    }

    // ---------- Verbindung testen ----------

    fun test(ctx: Context): String {
        val p = Prefs(ctx)
        if (!p.configured()) return "Bitte erst alles ausfuellen, einen Bilder-Ordner waehlen und speichern."
        if (!onWifi(ctx)) return "Kein WLAN. Die App sichert nur im WLAN."
        if (!reachable(p.host.trim())) return "Fritzbox ${p.host} nicht erreichbar. Bist du im Heimnetz?"
        return try {
            val folder = SmbFile(baseUrl(p), smbCtx(p))
            if (!folder.exists()) folder.mkdirs()
            val n = listItems(ctx, Uri.parse(p.treeUri), p.videos, YearMonth.now()).size
            "Verbindung ok, Zielordner ist beschreibbar.\nDateien im laufenden Monat im Handy-Ordner: $n"
        } catch (e: Exception) {
            "Fehler: ${e.message}"
        }
    }
}

package de.fotobackup

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.time.YearMonth

class MainActivity : ComponentActivity() {

    private lateinit var prefs: Prefs
    private lateinit var nameEdit: EditText
    private lateinit var folderLabel: TextView
    private lateinit var videosBox: CheckBox
    private lateinit var hostEdit: EditText
    private lateinit var pathEdit: EditText
    private lateinit var userEdit: EditText
    private lateinit var passEdit: EditText
    private lateinit var statusView: TextView
    private lateinit var logView: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            logView.text = prefs.logText().ifEmpty { "(noch nichts passiert)" }
            handler.postDelayed(this, 2500)
        }
    }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs.treeUri = uri.toString()
            showFolder()
        }
    }

    private val askNotif = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        buildUi()
        fillFromPrefs()

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresh)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refresh)
    }

    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()

    private fun label(text: String, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = if (bold) 20f else 14f
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(12), 0, dp(2))
    }

    private fun edit(hint: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(this).apply {
        this.hint = hint
        inputType = type
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun buildUi() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }
        val scroll = ScrollView(this).apply { addView(col) }
        setContentView(scroll)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }

        col.addView(label("Foto-Sicherung", bold = true))
        col.addView(label("Sichert am letzten Tag jedes Monats die Bilder dieses Monats auf den Stick der Fritzbox. Nur im WLAN und nur im Heimnetz. Wenn es am Stichtag nicht klappt, wird es beim naechsten Mal nachgeholt."))

        col.addView(label("Dein Name (Unterordner auf dem Stick)"))
        nameEdit = edit("z. B. Sven")
        col.addView(nameEdit)

        col.addView(label("Bilder-Ordner auf dem Handy"))
        folderLabel = TextView(this).apply { textSize = 14f }
        col.addView(folderLabel)
        col.addView(button("Ordner waehlen") { pickFolder.launch(null) })
        videosBox = CheckBox(this).apply { text = "Auch Videos sichern" }
        col.addView(videosBox)

        col.addView(label("Fritzbox (Adresse)"))
        hostEdit = edit("fritz.box", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        col.addView(hostEdit)

        col.addView(label("Zielordner auf dem Stick"))
        pathEdit = edit("z. B. FRITZ.NAS/Stickname/Foto-Backup")
        col.addView(pathEdit)

        col.addView(label("Fritzbox-Benutzer"))
        userEdit = edit("Benutzername")
        col.addView(userEdit)

        col.addView(label("Passwort"))
        passEdit = edit("Passwort", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        col.addView(passEdit)

        col.addView(View(this).apply { minimumHeight = dp(12) })
        col.addView(button("Speichern und Zeitplan aktivieren") { save() })
        col.addView(button("Verbindung testen") { testConnection() })
        col.addView(button("Jetzt sichern (laufender Monat)") { backupNow() })

        statusView = TextView(this).apply { textSize = 14f; setPadding(0, dp(8), 0, 0) }
        col.addView(statusView)

        col.addView(label("Protokoll", bold = true))
        logView = TextView(this).apply { textSize = 12f; setTextIsSelectable(true) }
        col.addView(logView)

        col.addView(label("Version ${BuildConfigInfo.version(this)}"))
    }

    private fun fillFromPrefs() {
        nameEdit.setText(prefs.name)
        hostEdit.setText(prefs.host)
        pathEdit.setText(prefs.path)
        userEdit.setText(prefs.user)
        passEdit.hint = if (prefs.hasPassword()) "(gespeichert, leer lassen zum Behalten)" else "Passwort"
        videosBox.isChecked = prefs.videos
        showFolder()
        showStatus()
    }

    private fun showFolder() {
        folderLabel.text = if (prefs.treeUri.isEmpty()) "(noch kein Ordner gewaehlt)"
        else Uri.decode(Uri.parse(prefs.treeUri).lastPathSegment ?: prefs.treeUri)
    }

    private fun showStatus() {
        statusView.text = if (prefs.completedMonth.isEmpty()) "Zeitplan: noch nicht aktiv."
        else "Zeitplan aktiv. Zuletzt vollstaendig gesichert: ${prefs.completedMonth}"
    }

    private fun save(): Boolean {
        prefs.name = nameEdit.text.toString().trim()
        prefs.host = hostEdit.text.toString().trim().ifEmpty { "fritz.box" }
        prefs.path = pathEdit.text.toString().trim()
        prefs.user = userEdit.text.toString().trim()
        val pw = passEdit.text.toString()
        if (pw.isNotEmpty()) prefs.password = pw
        prefs.videos = videosBox.isChecked

        if (!prefs.configured()) {
            Toast.makeText(this, "Bitte alle Felder ausfuellen und einen Ordner waehlen.", Toast.LENGTH_LONG).show()
            return false
        }
        // Erstes Mal: Vormonat gilt als erledigt, damit nichts Altes nachgeholt wird.
        if (prefs.completedMonth.isEmpty()) prefs.completedMonth = YearMonth.now().minusMonths(1).toString()
        Scheduler.enable(this)
        passEdit.setText("")
        passEdit.hint = "(gespeichert, leer lassen zum Behalten)"
        showStatus()
        Toast.makeText(this, "Gespeichert, Zeitplan aktiv.", Toast.LENGTH_SHORT).show()
        return true
    }

    private fun testConnection() {
        if (!save()) return
        statusView.text = "Teste Verbindung ..."
        Thread {
            val msg = try {
                Engine.test(applicationContext)
            } catch (e: Exception) {
                "Fehler: ${e.message}"
            }
            runOnUiThread { statusView.text = msg }
        }.start()
    }

    private fun backupNow() {
        if (!save()) return
        Scheduler.runNow(this)
        statusView.text = "Sicherung gestartet. Ergebnis steht unten im Protokoll."
    }
}

object BuildConfigInfo {
    fun version(ctx: android.content.Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }
}

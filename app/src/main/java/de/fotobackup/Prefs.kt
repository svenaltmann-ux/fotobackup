package de.fotobackup

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Verschluesselt das Passwort mit einem Schluessel aus dem Android Keystore. */
object Secret {
    private const val ALIAS = "fotobackup_key"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(
                ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return kg.generateKey()
    }

    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val iv = c.iv
        val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + ct, Base64.NO_WRAP)
    }

    fun decrypt(s: String): String {
        if (s.isEmpty()) return ""
        return try {
            val b = Base64.decode(s, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
            String(c.doFinal(b, 12, b.size - 12), Charsets.UTF_8)
        } catch (e: Exception) {
            ""
        }
    }
}

/** Alle Einstellungen der App. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("fotobackup", Context.MODE_PRIVATE)

    private fun s(k: String, def: String = "") = sp.getString(k, def) ?: def
    private fun put(k: String, v: String) = sp.edit().putString(k, v).apply()

    /** Name der Person, wird Unterordner auf dem Stick. */
    var name: String
        get() = s("name")
        set(v) = put("name", v)

    /** Gewaehlter Bilder-Ordner auf dem Handy (Storage-Access-Framework-URI). */
    var treeUri: String
        get() = s("treeUri")
        set(v) = put("treeUri", v)

    var host: String
        get() = s("host", "fritz.box")
        set(v) = put("host", v)

    /** Zielordner auf dem Stick, z. B. FRITZ.NAS/Stick/Foto-Backup */
    var path: String
        get() = s("path")
        set(v) = put("path", v)

    var user: String
        get() = s("user")
        set(v) = put("user", v)

    var password: String
        get() = Secret.decrypt(s("pw"))
        set(v) = put("pw", Secret.encrypt(v))

    var videos: Boolean
        get() = sp.getBoolean("videos", false)
        set(v) = sp.edit().putBoolean("videos", v).apply()

    /** Letzter vollstaendig gesicherter Monat, Format yyyy-MM. */
    var completedMonth: String
        get() = s("completedMonth")
        set(v) = put("completedMonth", v)

    /** Tag (yyyy-MM-dd), an dem zuletzt eine Fehlermeldung angezeigt wurde. */
    var lastErrorDay: String
        get() = s("lastErrorDay")
        set(v) = put("lastErrorDay", v)

    fun configured(): Boolean =
        name.isNotBlank() && treeUri.isNotBlank() && host.isNotBlank() &&
            path.isNotBlank() && user.isNotBlank() && password.isNotEmpty()

    fun hasPassword(): Boolean = s("pw").isNotEmpty()

    fun log(msg: String) {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd.MM. HH:mm"))
        val lines = s("log").split("\n").filter { it.isNotBlank() }.toMutableList()
        lines.add("$stamp  $msg")
        put("log", lines.takeLast(60).joinToString("\n"))
    }

    fun logText(): String = s("log").split("\n").filter { it.isNotBlank() }.reversed().joinToString("\n")
}

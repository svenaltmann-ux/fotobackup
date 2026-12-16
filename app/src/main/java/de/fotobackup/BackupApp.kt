package de.fotobackup

import android.app.Application
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

class BackupApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // jcifs-ng braucht MD4 fuer die Anmeldung. Android bringt nur eine abgespeckte BC-Version mit,
        // deshalb wird sie durch die vollstaendige ersetzt (hinten angehaengt).
        Security.removeProvider("BC")
        Security.addProvider(BouncyCastleProvider())
    }
}

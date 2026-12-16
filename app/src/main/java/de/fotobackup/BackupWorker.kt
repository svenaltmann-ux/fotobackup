package de.fotobackup

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import java.util.concurrent.CancellationException

object Notif {
    private const val CH = "backup"

    private fun ensure(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH, "Foto-Sicherung", NotificationManager.IMPORTANCE_LOW))
        }
    }

    fun foreground(ctx: Context): ForegroundInfo {
        ensure(ctx)
        val n = NotificationCompat.Builder(ctx, CH)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Foto-Sicherung")
            .setContentText("Bilder werden auf den Stick gesichert ...")
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(1, n)
        }
    }

    fun result(ctx: Context, text: String) {
        ensure(ctx)
        val n = NotificationCompat.Builder(ctx, CH)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("Foto-Sicherung")
            .setContentText(text)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(2, n)
        } catch (e: SecurityException) {
            // Benachrichtigungen nicht erlaubt
        }
    }
}

class BackupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo = Notif.foreground(applicationContext)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val manual = inputData.getBoolean("manual", false)
        try {
            val out = Engine.run(applicationContext, manual) {
                try {
                    setForeground(getForegroundInfo())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Vordergrund-Start nicht erlaubt: ohne weitermachen
                }
            }
            if (out.notify) Notif.result(applicationContext, out.text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Prefs(applicationContext).log("Fehler: ${e.message}")
        }
        Result.success()
    }
}

object Scheduler {
    /** Prueft alle 6 Stunden (nur im WLAN), ob eine Sicherung faellig ist. */
    fun enable(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<BackupWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("auto", ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    fun runNow(ctx: Context) {
        val req = OneTimeWorkRequestBuilder<BackupWorker>()
            .setInputData(workDataOf("manual" to true))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("manual", ExistingWorkPolicy.KEEP, req)
    }
}

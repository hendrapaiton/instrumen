package id.instrumen.android.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import id.instrumen.android.data.RetentionExecutor
import org.koin.core.context.GlobalContext
import java.util.concurrent.TimeUnit

/**
 * Retensi harian (`02` §9.2): adaptor WorkManager tipis di atas
 * [RetentionExecutor]. Tanpa syarat jaringan; kegagalan tidak di-retry
 * otomatis karena tidak ada operasi jaringan yang terlibat — run
 * terjadwal berikutnya akan mencoba lagi.
 */
class RetentionWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    // Exception apa pun menjadi Result.failure: worker tidak boleh crash dan
    // tidak di-retry otomatis (tidak ada operasi jaringan yang terlibat).
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    override suspend fun doWork(): Result = try {
        GlobalContext.get().get<RetentionExecutor>().runRetention()
        Result.success()
    } catch (throwable: Exception) {
        Result.failure()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "retention-daily"

        /** Penjadwalan idempotent: dipanggil dari Application.onCreate. */
        fun enqueue(context: Context) {
            val request = PeriodicWorkRequestBuilder<RetentionWorker>(1, TimeUnit.DAYS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}

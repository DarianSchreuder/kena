package org.kena.app.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import org.kena.app.ui.Kena

/** Runs one sync in the background. A failed run is tried again, waiting longer each time. */
class SyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result =
        when (Kena.container(applicationContext).engine.sync()) {
            is SyncOutcome.Failed -> Result.retry()
            // Trying again cannot help until the phone is paired.
            SyncOutcome.Done, SyncOutcome.NotPaired, SyncOutcome.PairAgain -> Result.success()
        }
}

/**
 * No network condition on purpose: Android does not count school Wi-Fi without internet as connected,
 * and the hub would then never be tried.
 */
object SyncSchedule {
    const val SOON = "kena.sync.soon"
    const val PERIODIC = "kena.sync.periodic"

    fun soon(context: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInitialDelay(5, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(SOON, ExistingWorkPolicy.KEEP, request)
    }

    fun periodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }
}

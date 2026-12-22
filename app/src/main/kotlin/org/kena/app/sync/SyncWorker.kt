package org.kena.app.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import org.kena.app.ui.Kena

/**
 * Runs one sync in the background. After a failure it tries again, waiting longer each time, for about a quarter of
 * an hour. After that the periodic run goes on by itself, so an unreachable hub does not drain the battery.
 */
class SyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val again = when (Kena.container(applicationContext).engine.sync()) {
            is SyncOutcome.Failed, SyncOutcome.Held -> true
            // Trying again cannot help until the phone is paired.
            SyncOutcome.Done, SyncOutcome.NotPaired, SyncOutcome.PairAgain -> false
        }
        SyncSchedule.failedAt = if (again) SystemClock.elapsedRealtime() else null
        val more = again && !inputData.getBoolean(SyncSchedule.PERIODIC, false) && runAttemptCount < SyncSchedule.RETRIES
        return if (more) Result.retry() else Result.success()
    }
}

/**
 * No network condition on purpose: Android does not count school Wi-Fi without internet as connected,
 * and the hub would then never be tried.
 */
object SyncSchedule {
    const val SOON = "kena.sync.soon"
    const val PERIODIC = "kena.sync.periodic"

    /** 30 seconds, then 1, 2, 4 and 8 minutes. */
    const val RETRIES = 5
    const val DELAY_SECONDS = 5L
    const val GAP_SECONDS = 30L

    /** When the last run failed, in time since the phone started. */
    @Volatile
    internal var failedAt: Long? = null

    /**
     * Something new to send, or a reason to think the hub can be reached. A run that is waiting after a failure is
     * brought forward, but never to less than [GAP_SECONDS] after that failure.
     */
    fun soon(context: Context) {
        val manager = WorkManager.getInstance(context)
        val current = manager.getWorkInfosForUniqueWork(SOON)
        current.addListener(
            {
                val policy = policy(runCatching { current.get() }.getOrDefault(emptyList()))
                if (policy != null) manager.enqueueUniqueWork(SOON, policy, request())
            },
            { it.run() },
        )
    }

    private fun request() = OneTimeWorkRequestBuilder<SyncWorker>()
        .setInitialDelay(delaySeconds(failedAt, SystemClock.elapsedRealtime()), TimeUnit.SECONDS)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .build()

    internal fun delaySeconds(failedAt: Long?, now: Long): Long {
        val since = failedAt?.let { (now - it) / 1000 } ?: return DELAY_SECONDS
        return (GAP_SECONDS - since).coerceIn(DELAY_SECONDS, GAP_SECONDS)
    }

    /** Null if a run that will pick up everything is due shortly anyway. */
    internal fun policy(work: List<WorkInfo>): ExistingWorkPolicy? {
        val open = work.filter { !it.state.isFinished }
        return when {
            // The first run failed and is waiting; one behind it may be waiting for that.
            open.any { it.state == WorkInfo.State.ENQUEUED && it.runAttemptCount > 0 } -> ExistingWorkPolicy.REPLACE
            open.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED } -> null
            // What was recorded just now may come too late for the run that is going on.
            open.isNotEmpty() -> ExistingWorkPolicy.APPEND_OR_REPLACE
            else -> ExistingWorkPolicy.KEEP
        }
    }

    fun periodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setInputData(workDataOf(PERIODIC to true)).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** Syncs when the phone joins Wi-Fi, with or without internet. Works while the app is in memory. */
    fun whenNetworkReturns(context: Context) {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = soon(context)
        }
        // Android allows only so many of these per app; without it the other ways of trying again still work.
        runCatching { context.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(request, callback) }
    }
}

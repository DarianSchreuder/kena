package org.kena.hub.backup

import java.time.Clock
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.kena.hub.data.HubData

/**
 * Backs up every night at [time], and at start if the last good backup is over a day old. It looks at the clock
 * every minute, so a PC that slept through the night catches up when it wakes.
 */
class NightlyBackup(
    private val data: HubData,
    private val clock: Clock = Clock.systemUTC(),
    private val time: LocalTime = LocalTime.of(22, 0),
) : AutoCloseable {
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "backup").apply { isDaemon = true } }
    private var next: ZonedDateTime? = null

    fun start() {
        timer.scheduleWithFixedDelay(::tick, 0, 1, TimeUnit.MINUTES)
    }

    internal fun tick() {
        // An exception would stop the timer for good. Failures are shown on the hub's backup page instead.
        runCatching {
            val now = ZonedDateTime.ofInstant(clock.instant(), data.zone)
            val due = next
            if (due != null && now < due) return
            val today = now.with(time)
            next = if (now < today) today else today.plusDays(1)
            val status = data.backupStatus()
            if (status.folder == null) return
            val last = status.lastSuccessMillis
            if (due != null || last == null || now.toInstant().toEpochMilli() - last > DAY_MILLIS) data.backUpNow()
        }
    }

    override fun close() {
        timer.shutdown()
        timer.awaitTermination(1, TimeUnit.MINUTES)
    }

    private companion object {
        const val DAY_MILLIS = 24 * 60 * 60 * 1000L
    }
}

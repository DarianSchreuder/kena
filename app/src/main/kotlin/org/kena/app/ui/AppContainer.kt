package org.kena.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.SystemClock
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.kena.app.data.KenaDatabase
import org.kena.app.data.PinStore
import org.kena.app.data.Recorder
import org.kena.app.data.Registers
import org.kena.app.sync.HubClient
import org.kena.app.sync.HubFinder
import org.kena.app.sync.Pairing
import org.kena.app.sync.SyncEngine
import org.kena.app.sync.SyncSchedule
import org.kena.app.sync.discoverHubs
import org.kena.app.sync.schoolRoute
import org.kena.core.CertificatePin

/** The few objects the whole app shares. Tests make their own with a test database and hub. */
class AppContainer(
    val context: Context,
    val db: KenaDatabase,
    hubClient: (String, CertificatePin) -> HubClient = { url, pin -> HubClient(url, pin, schoolRoute(context)) },
    discover: suspend () -> List<String> = { discoverHubs(context) },
    val now: () -> Long = System::currentTimeMillis,
    val elapsed: () -> Long = SystemClock::elapsedRealtime,
    val today: () -> LocalDate = { LocalDate.now() },
    val sendSoon: () -> Unit = { SyncSchedule.soon(context) },
    pinIterations: Int = 120_000,
) {
    /** For work that must finish even if the teacher leaves the screen. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val finder = HubFinder(discover, hubClient, now)
    val engine = SyncEngine(db, finder, now)
    val recorder = Recorder(db, now, sendSoon)
    val registers = Registers(db, recorder)
    val pins = PinStore(db, elapsed, pinIterations)
    val pairing = Pairing(db, engine, finder, now, "${Build.MANUFACTURER} ${Build.MODEL}".trim())
    val lock = Lock(elapsed)

    fun syncNow() {
        scope.launch(Dispatchers.IO) { engine.sync() }
    }
}

/** Opens the database once per process, for the screens and the background sync alike. */
@SuppressLint("StaticFieldLeak") // Holds only the application context.
object Kena {
    private val mutex = Mutex()
    @Volatile
    private var container: AppContainer? = null

    /** The container if it is already open, for an activity that is being rebuilt. */
    fun current(): AppContainer? = container

    /** For tests. */
    fun install(replacement: AppContainer?) {
        container = replacement
    }

    suspend fun container(context: Context): AppContainer = mutex.withLock {
        container ?: withContext(Dispatchers.IO) {
            val application = context.applicationContext
            AppContainer(application, KenaDatabase.open(application)).also {
                SyncSchedule.periodic(application)
                SyncSchedule.soon(application)
                SyncSchedule.whenNetworkReturns(application)
                container = it
            }
        }
    }
}

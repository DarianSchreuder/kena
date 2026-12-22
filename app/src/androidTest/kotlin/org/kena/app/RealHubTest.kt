package org.kena.app

import android.Manifest
import android.graphics.Bitmap
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.app.data.PhotoRow
import org.kena.app.sync.PairOutcome
import org.kena.app.sync.SyncOutcome
import org.kena.app.sync.typedInvite
import org.kena.core.AttendanceStatus
import org.kena.core.GroupId
import org.kena.core.LearnerId
import org.kena.core.SessionKey

/**
 * The app's own pairing and sync against a running hub that has learners in a class 8A. Needs -PhubUrl, -PhubPin
 * and -PhubCode, an unused pairing code. Fails, rather than skips, without them.
 */
@RunWith(AndroidJUnit4::class)
class RealHubTest {
    @get:Rule
    val localNetwork: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= 37) GrantPermissionRule.grant(Manifest.permission.ACCESS_LOCAL_NETWORK)
        else GrantPermissionRule.grant()

    private fun argument(name: String): String =
        checkNotNull(InstrumentationRegistry.getArguments().getString(name)) { "Run a hub and pass -P$name=..." }

    @Test
    fun pairsDownloadsAndSendsARegisterAndAPhoto() = runBlocking {
        TestPhone("real-hub").use { phone ->
            val invite = checkNotNull(typedInvite(argument("hubUrl"), argument("hubPin"), argument("hubCode")))
            assertEquals(PairOutcome.Done, phone.app.pairing.pair(invite, sameHubOnly = false))
            assertEquals(SyncOutcome.Done, phone.app.engine.sync())

            val group = phone.db.school().groups().single { it.name == "8A" }
            val members = phone.db.school().members(group.id).map(::LearnerId)
            assertTrue(members.size > 2)
            val session = SessionKey(GroupId(group.id), LocalDate.now())
            phone.app.registers.scan(session, members[0], late = false)
            phone.app.registers.scan(session, members[1], late = true)
            phone.app.registers.mark(session, members[1], AttendanceStatus.EXCUSED, "Made-up reason")
            phone.app.registers.submit(session, members)
            val picture = ByteArrayOutputStream()
            Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, picture)
            phone.db.school().putPhoto(PhotoRow(members[0].value, null, picture.toByteArray()))

            assertEquals(SyncOutcome.Done, phone.app.engine.sync())

            assertEquals(0, phone.db.events().waitingCount())
            assertEquals(emptyList<Any>(), phone.db.events().refused())
            assertNotNull(phone.db.school().photo(members[0].value)!!.version)
            assertEquals(SyncOutcome.Done, phone.app.engine.sync())
        }
    }
}

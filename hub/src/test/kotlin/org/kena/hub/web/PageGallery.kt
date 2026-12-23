package org.kena.hub.web

import java.nio.file.Path
import java.time.LocalDate
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.kena.core.AttendanceStatus
import org.kena.core.DeviceId
import org.kena.core.MadeUpSchool
import org.kena.core.Payload
import org.kena.core.RefusalReason
import org.kena.core.SessionKey
import org.kena.hub.data.BackupStatus
import org.kena.hub.data.Phone
import org.kena.hub.data.RefusedUpload

/** Saves the pages with a busy made-up morning, for looking at the design. Runs only with KENA_GALLERY=folder. */
@EnabledIfEnvironmentVariable(named = "KENA_GALLERY", matches = ".+")
class PageGallery : WebTest() {
    private val folder = Path.of(System.getenv("KENA_GALLERY") ?: ".")
    private val date = LocalDate.parse("2027-01-20")

    private fun busyMorning() {
        val teachers = MadeUpSchool.teachers
        MadeUpSchool.registerClasses.take(15).forEachIndexed { i, group ->
            val session = SessionKey(group.id, date)
            val absent = setOf(3 + i % 4, 11, 17 - i % 5)
            group.members.forEachIndexed { n, learner ->
                val status = when {
                    n in absent -> if (n == 11) AttendanceStatus.EXCUSED else AttendanceStatus.ABSENT
                    n == 8 -> AttendanceStatus.LATE
                    else -> AttendanceStatus.PRESENT
                }
                if (i < 13 || n < 9) {
                    val reason = if (status == AttendanceStatus.EXCUSED) "Clinic" else null
                    hub.upload(teachers[i].id, Payload.Attendance(session, learner, status, reason))
                }
            }
            if (i < 13) hub.upload(teachers[i].id, Payload.Submitted(session, group.members))
        }
        val first = MadeUpSchool.registerClasses[0]
        hub.upload(teachers[4].id, Payload.Attendance(SessionKey(first.id, date), first.members[1], AttendanceStatus.ABSENT))
        val learners = MadeUpSchool.learners
        listOf("M1" to 0, "D101" to 0, "D102" to 5, "M2" to 7, "D301" to 9).forEach { (code, n) ->
            val known = MadeUpSchool.codes.first { it.code == code }
            hub.upload(teachers[n].id, Payload.Incident(learners[n].id, code, known.level, known.points, "Made-up note", "Classroom"))
        }
        hub.upload(teachers[2].id, Payload.Incident(learners[12].id, "D501", 5, 50, "Made-up note", "School gate"))
        teachers.take(6).forEachIndexed { i, teacher ->
            hub.phoneList.add(Phone(DeviceId("phone-$i"), teacher.id, "Samsung A1$i", hub.now, hub.now, i == 5))
        }
        hub.refusedList.add(RefusedUpload(7, DeviceId("phone-1"), RefusalReason.INVALID, hub.now, "{\"made\":\"up\"}", false))
        hub.backup = BackupStatus(Path.of("/media/usb/Kena"), hub.now - 9 * 3_600_000, Path.of("/media/usb/Kena/kena-2027-01-19.backup"), null)
        hub.now = hub.at("2027-01-20T08:20")
    }

    @Test
    fun save() {
        busyMorning()
        folder.createDirectories()
        val head = signedIn("head")
        fun save(name: String, answer: Answer) = folder.resolve("$name.html").writeText(answer.text)
        folder.resolve("kena.css").writeBytes(head.get("/kena.css").bytes)
        save("00-login", browser().get("/login"))
        val item = head.get("/packs/attendance").page.select("input[name=item]").map { it.attr("value") }
        item.take(2).forEach { head.post("/packs/tick", "item" to it, "view" to "attendance", "date" to "$date") }
        listOf(
            "01-home" to "/", "02-registers" to "/registers", "03-conflicts" to "/conflicts", "04-problems" to "/problems",
            "05-attendance" to "/packs/attendance", "06-incidents" to "/packs/incidents", "07-reviews" to "/reviews",
            "08-learners" to "/learners", "09-learner" to "/learners/${MadeUpSchool.learners[0].id.value}", "10-cards" to "/cards",
            "11-groups" to "/groups", "12-codes" to "/codes", "13-import" to "/import", "14-people" to "/people",
            "15-phones" to "/phones", "16-carried" to "/carried", "17-backup" to "/backup",
        ).forEach { (name, path) -> save(name, head.get(path)) }
        head.refresh("/phones")
        save("18-pair", head.post("/phones/invite", "person" to MadeUpSchool.teachers[0].id.value))
    }
}

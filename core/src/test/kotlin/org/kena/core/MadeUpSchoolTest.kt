package org.kena.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MadeUpSchoolTest {
    private val school = MadeUpSchool
    private val ids = school.learners.map { it.id }

    @Test
    fun `there are 500 learners with unique IDs, numbers and names`() {
        assertEquals(500, school.learners.size)
        assertEquals(500, ids.toSet().size)
        assertEquals(500, school.learners.map { it.sasamsNumber }.toSet().size)
        assertEquals(500, school.learners.map { it.surname to it.firstNames }.toSet().size)
        assertTrue(school.learners.all { it.sasamsNumber.startsWith("TEST") && it.grade in 8..12 })
    }

    @Test
    fun `each learner is in exactly one of 20 register classes of 25`() {
        assertEquals(20, school.registerClasses.size)
        assertEquals(20, school.registerClasses.map { it.id }.toSet().size)
        assertEquals(20, school.registerClasses.map { it.name }.toSet().size)
        assertTrue(school.registerClasses.all { it.members.size == 25 && it.kind == GroupKind.REGISTER_CLASS })
        val placed = school.registerClasses.flatMap { it.members }
        assertEquals(500, placed.size)
        assertEquals(ids.toSet(), placed.toSet())
    }

    @Test
    fun `subject groups hold real learners of one grade`() {
        val byId = school.learners.associateBy { it.id }
        assertEquals(20, school.subjectGroups.map { it.id }.toSet().size)
        for (group in school.subjectGroups) {
            assertEquals(GroupKind.SUBJECT, group.kind)
            assertEquals(25, group.members.toSet().size)
            assertEquals(1, group.members.map { byId.getValue(it).grade }.toSet().size, group.name)
        }
    }

    @Test
    fun `there are 25 teachers and a principal, deputy and clerk`() {
        assertEquals(25, school.teachers.size)
        assertTrue(school.teachers.all { it.role == Role.TEACHER })
        assertEquals(28, school.people.map { it.id }.toSet().size)
        assertEquals(Role.PRINCIPAL, school.principal.role)
        assertEquals(Role.DESIGNATED, school.deputy.role)
        assertEquals(Role.CLERK, school.clerk.role)
    }

    @Test
    fun `repeated access gives the same values`() {
        assertEquals(school.learners, MadeUpSchool.learners)
        assertEquals(school.cards, MadeUpSchool.cards)
        assertEquals(school.registerClasses, MadeUpSchool.registerClasses)
        assertEquals(school.teachers, MadeUpSchool.teachers)
        // Seeded, so the first run of another process gives the same tokens too.
        val random = java.util.Random(2027)
        assertEquals(List(500) { QrCard.random(random) }, school.cards.map { it.card }.filterIsInstance<QrCard>())
    }

    @Test
    fun `every learner has a unique valid QR code and a chip`() {
        val tokens = school.cards.map { it.card }.filterIsInstance<QrCard>()
        assertEquals(500, tokens.toSet().size)
        assertTrue(tokens.all { QrCard.parse(it.token) == it })
        assertEquals(1000, school.cards.map { it.card }.toSet().size)
        for ((learner, cards) in school.cards.groupBy { it.learner }) {
            assertEquals(1, cards.count { it.card is QrCard }, learner.value)
            assertEquals(1, cards.count { it.card is LfCard }, learner.value)
        }
        assertEquals(ids.toSet(), school.cards.map { it.learner }.toSet())
    }

    @Test
    fun `the only 24-bit clash is between learners 1 and 2`() {
        val clashes = school.cards.filter { it.card is LfCard }
            .groupBy({ (it.card as LfCard).value and 0xFFFFFF }, { it.learner })
            .values.filter { it.size > 1 }
        assertEquals(listOf(listOf(ids[0], ids[1])), clashes)
    }

    @Test
    fun `every card finds its owner`() {
        val directory = CardDirectory(school.cards)
        for (linked in school.cards) assertEquals(ScanResult.Found(linked.learner), directory.find(linked.card))
    }
}

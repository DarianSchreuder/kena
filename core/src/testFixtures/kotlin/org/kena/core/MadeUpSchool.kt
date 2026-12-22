package org.kena.core

import java.util.Random

/**
 * An invented school, the same on every run: 500 learners, 20 register classes, 25 teachers, plus a
 * principal, a deputy and a clerk. Surnames are trees and learner numbers start with TEST, so nobody can
 * mistake them for real people.
 */
object MadeUpSchool {
    private val firstNames = listOf(
        "Amber", "Basil", "Coral", "Dawn", "Eden", "Fern", "Gale", "Hazel", "Iris", "Jade", "Kit", "Lark", "Moss",
        "Nova", "Opal", "Pearl", "Quill", "Rain", "Sky", "Tansy", "Umber", "Vale", "Wren", "Xanthe", "Yarrow",
    )
    private val surnames = listOf(
        "Acacia", "Baobab", "Cedar", "Duiker-Berry", "Ebony", "Fig", "Guava", "Hornbeam", "Ironwood", "Jackalberry",
        "Karee", "Leadwood", "Marula", "Naboom", "Olive", "Protea", "Quiver Tree", "Rooibos", "Sneezewood", "Yellowwood",
    )

    /** Surname and first name never repeat as a pair: 25 x 20 = 500. */
    val learners: List<Learner> = List(500) { i ->
        Learner(
            id = LearnerId("learner-%03d".format(i + 1)),
            sasamsNumber = "TEST%05d".format(i + 1),
            surname = surnames[i % 20],
            firstNames = firstNames[(i / 20 + i % 20) % 25],
            grade = 8 + i / 100,
        )
    }

    /** 8A to 12D, 25 learners each. */
    val registerClasses: List<Group> = learners.chunked(25).mapIndexed { i, members ->
        val name = "${8 + i / 4}${'A' + i % 4}"
        Group(GroupId("class-$name"), name, GroupKind.REGISTER_CLASS, members.map { it.id })
    }

    /** Four subjects a grade, each mixing learners from all four classes. */
    val subjectGroups: List<Group> = learners.groupBy { it.grade }.flatMap { (grade, inGrade) ->
        listOf("Maths", "History", "Biology", "Art").mapIndexed { i, subject ->
            val members = inGrade.filterIndexed { n, _ -> n % 4 == i }.map { it.id }
            Group(GroupId("subject-$grade-$subject"), "Grade $grade $subject", GroupKind.SUBJECT, members)
        }
    }

    val teachers: List<Person> = List(25) { i ->
        Person(PersonId("teacher-%02d".format(i + 1)), "Teacher ${firstNames[i]}", Role.TEACHER)
    }
    val principal = Person(PersonId("principal"), "Principal Example", Role.PRINCIPAL)
    val deputy = Person(PersonId("deputy"), "Deputy Example", Role.DESIGNATED)
    val clerk = Person(PersonId("clerk"), "Clerk Example", Role.CLERK)
    val people: List<Person> = teachers + listOf(principal, deputy, clerk)

    /** Every learner has a QR code and a chip. Learners 1 and 2 have chips that share their lower 24 bits. */
    val cards: List<LinkedCard> = Random(2027).let { random ->
        learners.flatMapIndexed { i, learner ->
            val chip = if (i == 1) 0x0200000001L else 0x0100000001L + i
            listOf(LinkedCard(QrCard.random(random), learner.id), LinkedCard(LfCard.of(chip, 40), learner.id))
        }
    }

    /** Invented codes. The real ones come from the school's SA-SAMS menu 1.11. */
    val codes: List<IncidentCode> = listOf(
        IncidentCode("M1", "Helped another learner", IncidentKind.MERIT, null, 5),
        IncidentCode("M2", "Excellent work", IncidentKind.MERIT, null, 10),
        IncidentCode("D101", "Homework not done", IncidentKind.DEMERIT, 1, 1),
        IncidentCode("D102", "Late for class", IncidentKind.DEMERIT, 1, 1),
        IncidentCode("D201", "Skipped class", IncidentKind.DEMERIT, 2, 5),
        IncidentCode("D301", "Vandalism", IncidentKind.DEMERIT, 3, 10),
        IncidentCode("D401", "Fighting", IncidentKind.DEMERIT, 4, 20),
        IncidentCode("D501", "Serious misconduct", IncidentKind.DEMERIT, 5, 50),
    )
}

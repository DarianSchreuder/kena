package org.kena.hub.packs

import org.kena.core.Group
import org.kena.core.GroupKind
import org.kena.core.Learner
import org.kena.core.LearnerId

/** The order in which clerks work through people: surname, then first names. */
val bySurname: Comparator<Learner> =
    compareBy<Learner, String>(String.CASE_INSENSITIVE_ORDER) { it.surname }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.firstNames }
        .thenBy { it.sasamsNumber }

val Learner.listName: String get() = "$surname, $firstNames"

/** Register classes by grade, then name. The grade is the number the name starts with, as in `10B`. */
fun registerClasses(groups: Collection<Group>, learners: Collection<Learner>): List<Group> {
    val grades = learners.associate { it.id to it.grade }
    fun grade(group: Group) = group.name.takeWhile(Char::isDigit).toIntOrNull()
        ?: group.members.mapNotNull(grades::get).minOrNull()
        ?: Int.MAX_VALUE
    return groups.filter { it.kind == GroupKind.REGISTER_CLASS }.sortedWith(compareBy(::grade).thenBy { it.name })
}

/** The register class each learner is in today. */
fun classNames(groups: Collection<Group>): Map<LearnerId, String> = groups
    .filter { it.kind == GroupKind.REGISTER_CLASS && it.active }
    .flatMap { group -> group.members.map { it to group.name } }
    .toMap()

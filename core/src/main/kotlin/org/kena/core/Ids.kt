package org.kena.core

import java.time.LocalDate
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** The hub's own ID for a learner. The SA-SAMS learner number is a separate field on [Learner]. */
@Serializable @JvmInline value class LearnerId(val value: String)

@Serializable @JvmInline value class PersonId(val value: String)

@Serializable @JvmInline value class DeviceId(val value: String)

@Serializable @JvmInline value class GroupId(val value: String)

@Serializable @JvmInline value class EventId(val value: String) {
    companion object {
        fun random() = EventId(UUID.randomUUID().toString())
    }
}

/** Dates travel as `2027-01-20`. */
object LocalDateSerializer : KSerializer<LocalDate> {
    override val descriptor = PrimitiveSerialDescriptor("org.kena.LocalDate", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: LocalDate) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): LocalDate = LocalDate.parse(decoder.decodeString())
}

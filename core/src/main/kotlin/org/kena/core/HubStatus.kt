package org.kena.core

import kotlinx.serialization.Serializable

/** Reply to `GET /v1/status`. Holds no school or learner data, because it needs no login. */
@Serializable
data class HubStatus(val service: String, val protocolVersion: Int, val timeMillis: Long)

const val HUB_SERVICE_NAME = "kena-hub"
const val PROTOCOL_VERSION = 1

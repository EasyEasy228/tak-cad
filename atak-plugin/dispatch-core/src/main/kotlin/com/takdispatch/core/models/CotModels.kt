package com.takdispatch.core.models

import java.time.Duration
import java.time.Instant

data class GeoPoint(
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val hae: Double = 0.0,
    val ce: Double = 10.0,
    val le: Double = 10.0
)

data class DispatchUnit(
    val status: UnitStatus = UnitStatus.INACTIVE,
    val incidentId: String? = null,
    val alertRadiusMeters: Int = DEFAULT_ALERT_RADIUS_METERS,
    val battery: Int? = null
) {
    companion object {
        const val DEFAULT_ALERT_RADIUS_METERS = 1500
    }
}

data class UnitCotEvent(
    val uid: String = "",
    val type: String = "a-f-G-U-C",
    val timeUtc: Instant = Instant.now(),
    val startUtc: Instant = timeUtc,
    val staleUtc: Instant = timeUtc.plus(Duration.ofMinutes(5)),
    val how: String = "m-g",
    val point: GeoPoint = GeoPoint(),
    val callsign: String? = null,
    val speedMps: Double? = null,
    val teamName: String? = null,
    val teamRole: String? = null,
    val dispatchUnit: DispatchUnit = DispatchUnit()
) {
    fun resolveSquadKey(): String {
        if (type.startsWith("a-f-G-E-V", ignoreCase = true)) return "VEHICLES"
        val cs = callsign?.trim()
        if (!cs.isNullOrEmpty()) {
            val dash = cs.indexOf('-')
            if (dash > 1) return cs.substring(0, dash).trim().uppercase()
        }
        val tn = teamName?.trim()
        if (!tn.isNullOrEmpty()) return tn
        return "SOLO"
    }
}

data class IncidentPhoto(
    val url: String = "",
    val localHash: String = ""
)

data class IncidentLogEntry(
    val time: String = "",
    val unit: String = "",
    val text: String = ""
)

data class MedevacData(
    val title: String = "",
    val freq: String? = null,
    val urgent: Int = 1,
    val priority: Int = 0,
    val routine: Int = 0,
    val equipmentNone: Boolean = true,
    val security: Int = 0,
    val hlzMarking: Int = 3,
    val terrainNone: Boolean = true,
    val extraAttributes: Map<String, String> = emptyMap()
)

data class DispatchIncident(
    val id: String = "",
    val category: String = "OTHER",
    val priority: IncidentPriority = IncidentPriority.NORMAL,
    val state: IncidentState = IncidentState.UNVERIFIED,
    val creatorUid: String = "",
    val linkedUid: String? = null,
    val assignedUnits: List<String> = emptyList(),
    val createdAtUtc: Instant = Instant.now(),
    val updatedAtUtc: Instant? = null,
    val notes: String? = null,
    val videoUrl: String? = null,
    val attachments: List<IncidentPhoto> = emptyList(),
    val logs: List<IncidentLogEntry> = emptyList()
)

data class IncidentCotEvent(
    val uid: String = "",
    val type: String = TYPE_NORMAL,
    val timeUtc: Instant = Instant.now(),
    val startUtc: Instant = timeUtc,
    val staleUtc: Instant = timeUtc.plus(Duration.ofHours(6)),
    val how: String = "h-g-i-g-o",
    val point: GeoPoint = GeoPoint(),
    val callsign: String = "",
    val incident: DispatchIncident = DispatchIncident(),
    val medevac: MedevacData? = null
) {
    val effectiveUpdatedAtUtc: Instant
        get() = incident.updatedAtUtc ?: timeUtc

    companion object {
        const val TYPE_NORMAL = "b-m-p-s-p-loc"
        const val TYPE_EMERGENCY = "b-r-f-h-c"
        const val UID_PREFIX = "DISPATCH-"

        fun buildUid(incidentId: String): String = UID_PREFIX + incidentId

        fun resolveCotType(priority: IncidentPriority, state: IncidentState): String {
            if (state == IncidentState.CLOSED) return TYPE_NORMAL
            return if (priority == IncidentPriority.EMERGENCY) TYPE_EMERGENCY else TYPE_NORMAL
        }

        fun computeStaleUtc(timeUtc: Instant, state: IncidentState): Instant {
            return if (state == IncidentState.CLOSED) {
                timeUtc.plus(Duration.ofMinutes(5))
            } else {
                timeUtc.plus(Duration.ofHours(6))
            }
        }
    }
}

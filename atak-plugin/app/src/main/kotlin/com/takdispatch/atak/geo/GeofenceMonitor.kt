package com.takdispatch.atak.geo

import com.takdispatch.atak.state.DispatchSnapshot
import com.takdispatch.core.models.GeoPoint
import com.takdispatch.core.models.IncidentState
import com.takdispatch.core.models.UnitStatus
import kotlin.math.*

sealed class GeofenceEvent {
    data class AutoOnScene(val incidentId: String, val distanceMeters: Double) : GeofenceEvent()
    data class PatrolPerimeterWarning(
        val incidentId: String,
        val category: String,
        val distanceMeters: Double
    ) : GeofenceEvent()
}

class GeofenceMonitor {

    companion object {
        const val ON_SCENE_RADIUS_M = 50.0
        const val PERIMETER_RADIUS_M = 200.0
        private const val PERIMETER_RESET_RADIUS_M = 250.0
        private const val EARTH_RADIUS_M = 6371000.0

        fun haversineMeters(a: GeoPoint, b: GeoPoint): Double {
            val dLat = Math.toRadians(b.lat - a.lat)
            val dLon = Math.toRadians(b.lon - a.lon)
            val sinLat = sin(dLat / 2.0)
            val sinLon = sin(dLon / 2.0)
            val h = sinLat * sinLat +
                cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sinLon * sinLon
            return 2.0 * EARTH_RADIUS_M * atan2(sqrt(h), sqrt(1.0 - h))
        }
    }

    private val warnedPerimeterIncidents = hashSetOf<String>()

    fun evaluate(selfPosition: GeoPoint, myUid: String, snapshot: DispatchSnapshot): List<GeofenceEvent> {
        val events = mutableListOf<GeofenceEvent>()

        // 1) 50 m Auto On-Scene for our assigned EN_ROUTE incident
        val active = snapshot.activeIncident
        if (snapshot.myStatus == UnitStatus.ASSIGNED &&
            active != null &&
            active.incident.state == IncidentState.EN_ROUTE
        ) {
            val dist = haversineMeters(selfPosition, active.point)
            if (dist <= ON_SCENE_RADIUS_M) {
                events.add(GeofenceEvent.AutoOnScene(active.incident.id, dist))
            }
        }

        // 2) 200 m Auto-Perimeter warning for free PATROL units near another unit's active incident
        if (snapshot.myStatus == UnitStatus.PATROL) {
            val activeIds = hashSetOf<String>()
            for (evt in snapshot.openIncidents) {
                val inc = evt.incident
                if (inc.state == IncidentState.CLOSED || inc.assignedUnits.contains(myUid)) continue
                activeIds.add(inc.id)
                val dist = haversineMeters(selfPosition, evt.point)
                if (dist <= PERIMETER_RADIUS_M) {
                    if (warnedPerimeterIncidents.add(inc.id)) {
                        events.add(GeofenceEvent.PatrolPerimeterWarning(inc.id, inc.category, dist))
                    }
                } else if (dist >= PERIMETER_RESET_RADIUS_M) {
                    warnedPerimeterIncidents.remove(inc.id)
                }
            }
            warnedPerimeterIncidents.retainAll(activeIds)
        }

        return events
    }
}

package com.takdispatch.takx

import com.takdispatch.core.logic.EtaCalculator
import com.takdispatch.core.logic.IncidentConflictResolver
import com.takdispatch.core.models.*
import com.takdispatch.core.xml.CotXmlSerializer
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.*

enum class IncidentFilter {
    ALL, UNVERIFIED, UNASSIGNED, ASSIGNED, EMERGENCY, ARCHIVE
}

data class SquadPill(
    val squadKey: String,
    val patrolCount: Int,
    val assignedCount: Int,
    val totalCount: Int
) {
    val summary: String
        get() = "$squadKey ($patrolCount/$totalCount)"
}

data class LiveReportRow(
    val time: String,
    val incidentId: String,
    val unit: String,
    val text: String,
    val priority: IncidentPriority
)

data class TakxSnapshot(
    val incidents: List<IncidentCotEvent>,
    val units: List<UnitCotEvent>,
    val filter: IncidentFilter,
    val selectedIncidentId: String?,
    val compactMesh: Boolean
) {
    val activeIncidents: List<IncidentCotEvent>
        get() = incidents.filter { it.incident.state != IncidentState.CLOSED }
            .sortedWith(
                compareByDescending<IncidentCotEvent> { priorityRank(it.incident.priority) }
                    .thenByDescending { it.incident.createdAtUtc }
            )

    val archivedIncidents: List<IncidentCotEvent>
        get() = incidents.filter { it.incident.state == IncidentState.CLOSED }
            .sortedByDescending { it.effectiveUpdatedAtUtc }

    val visibleIncidents: List<IncidentCotEvent>
        get() = when (filter) {
            IncidentFilter.ALL -> activeIncidents
            IncidentFilter.UNVERIFIED -> activeIncidents.filter { it.incident.state == IncidentState.UNVERIFIED }
            IncidentFilter.UNASSIGNED -> activeIncidents.filter { it.incident.assignedUnits.isEmpty() }
            IncidentFilter.ASSIGNED -> activeIncidents.filter { it.incident.assignedUnits.isNotEmpty() }
            IncidentFilter.EMERGENCY -> activeIncidents.filter { it.incident.priority == IncidentPriority.EMERGENCY }
            IncidentFilter.ARCHIVE -> archivedIncidents
        }

    val selectedIncident: IncidentCotEvent?
        get() = incidents.firstOrNull { it.incident.id == selectedIncidentId }

    val squadBar: List<SquadPill>
        get() = units.groupBy { it.resolveSquadKey() }
            .entries
            .sortedBy { it.key }
            .map { (k, list) ->
                SquadPill(
                    squadKey = k,
                    patrolCount = list.count { it.dispatchUnit.status == UnitStatus.PATROL },
                    assignedCount = list.count { it.dispatchUnit.status == UnitStatus.ASSIGNED },
                    totalCount = list.size
                )
            }

    val liveReports: List<LiveReportRow>
        get() = incidents.flatMap { evt ->
            evt.incident.logs.map { log ->
                LiveReportRow(log.time, evt.incident.id, log.unit, log.text, evt.incident.priority)
            }
        }.takeLast(40).reversed()

    companion object {
        fun priorityRank(p: IncidentPriority): Int = when (p) {
            IncidentPriority.EMERGENCY -> 3
            IncidentPriority.URGENT -> 2
            IncidentPriority.NORMAL -> 1
        }
    }
}

class TakxDispatchStore(
    private val dispatcherCallsign: String = "TAKX-DISPATCH",
    private val dispatcherUid: String = "TAKX-DISPATCHER-1",
    private val onPublishCot: (String) -> Unit,
    private val onEmergencyAlert: (IncidentCotEvent) -> Unit
) {
    private val incidents = ConcurrentHashMap<String, IncidentCotEvent>()
    private val units = ConcurrentHashMap<String, UnitCotEvent>()
    private val listeners = CopyOnWriteArrayList<(TakxSnapshot) -> Unit>()
    private val counter = AtomicInteger(100)
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())

    @Volatile var filter: IncidentFilter = IncidentFilter.ALL
        private set
    @Volatile var selectedIncidentId: String? = null
        private set
    @Volatile var compactMesh: Boolean = false
        private set

    fun addListener(listener: (TakxSnapshot) -> Unit) {
        listeners.add(listener)
        listener(snapshot())
    }

    fun removeListener(listener: (TakxSnapshot) -> Unit) {
        listeners.remove(listener)
    }

    fun snapshot(): TakxSnapshot = TakxSnapshot(
        incidents = incidents.values.toList(),
        units = units.values.sortedBy { it.callsign ?: it.uid },
        filter = filter,
        selectedIncidentId = selectedIncidentId,
        compactMesh = compactMesh
    )

    fun setFilter(newFilter: IncidentFilter) {
        filter = newFilter
        emit()
    }

    fun selectIncident(id: String?) {
        selectedIncidentId = id
        emit()
    }

    fun toggleCompactMesh(): Boolean {
        compactMesh = !compactMesh
        emit()
        return compactMesh
    }

    fun resolveCallsign(uid: String): String =
        units[uid]?.callsign?.takeIf { it.isNotBlank() } ?: uid

    fun ingestCotXml(xml: String) {
        if (xml.isBlank()) return

        if (xml.contains("<dispatch_incident")) {
            val rawIncoming = CotXmlSerializer.parseIncidentEvent(xml) ?: return
            val maxFuture = Instant.now().plusSeconds(300)
            val incoming = if (rawIncoming.effectiveUpdatedAtUtc.isAfter(maxFuture)) {
                rawIncoming.copy(
                    timeUtc = if (rawIncoming.timeUtc.isAfter(maxFuture)) maxFuture else rawIncoming.timeUtc,
                    incident = rawIncoming.incident.copy(updatedAtUtc = maxFuture)
                )
            } else rawIncoming
            val id = incoming.incident.id
            val existing = incidents[id]
            if (existing == null && incidents.size >= 500) {
                val oldestClosed = incidents.values
                    .filter { it.incident.state == IncidentState.CLOSED }
                    .minByOrNull { it.effectiveUpdatedAtUtc }
                if (oldestClosed != null) incidents.remove(oldestClosed.incident.id) else return
            }
            val resolved = if (existing == null) incoming else IncidentConflictResolver.resolve(existing, incoming)
            incidents[id] = resolved
            if (existing == null && resolved.incident.priority == IncidentPriority.EMERGENCY && resolved.incident.state != IncidentState.CLOSED) {
                onEmergencyAlert(resolved)
            }
            emit()
            return
        }

        if (xml.contains("<dispatch_unit")) {
            val unit = CotXmlSerializer.parseUnitEvent(xml) ?: return
            if (unit.uid.isNotBlank()) {
                units[unit.uid] = unit
                emit()
            }
        }
    }

    fun createIncident(
        category: String,
        priority: IncidentPriority,
        lat: Double,
        lon: Double,
        notes: String,
        initialUnitUids: List<String> = emptyList()
    ): IncidentCotEvent {
        val id = "INC-${counter.incrementAndGet()}"
        val now = Instant.now()
        val assigned = initialUnitUids.distinct()
        val state = if (assigned.isNotEmpty()) IncidentState.EN_ROUTE else IncidentState.PENDING
        val medevac = if (priority == IncidentPriority.EMERGENCY) {
            MedevacData(title = "$id $category", urgent = 1)
        } else null

        val evt = IncidentCotEvent(
            uid = IncidentCotEvent.buildUid(id),
            type = IncidentCotEvent.resolveCotType(priority, state),
            timeUtc = now,
            startUtc = now,
            staleUtc = IncidentCotEvent.computeStaleUtc(now, state),
            point = GeoPoint(lat = lat, lon = lon),
            callsign = "$id [$category]",
            incident = DispatchIncident(
                id = id,
                category = category,
                priority = priority,
                state = state,
                creatorUid = dispatcherUid,
                assignedUnits = assigned,
                createdAtUtc = now,
                updatedAtUtc = now,
                notes = notes.ifBlank { null },
                logs = listOf(IncidentLogEntry(timeFmt.format(now), dispatcherCallsign, "Создан в TAKX"))
            ),
            medevac = medevac
        )
        incidents[id] = evt
        selectedIncidentId = id
        publish(evt)
        emit()
        return evt
    }

    fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val s = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2).pow(2)
        return 2 * r * atan2(sqrt(s), sqrt(1 - s))
    }

    fun formatEta(meters: Double, russian: Boolean): String =
        EtaCalculator.formatEta(EtaCalculator.estimateSeconds(meters), russian)

    fun formatAge(since: Instant, russian: Boolean): String {
        val s = Duration.between(since, Instant.now()).seconds.coerceAtLeast(0)
        return when {
            s < 60 -> if (russian) "${s}с" else "${s}s"
            s < 3600 -> if (russian) "${s / 60}м" else "${s / 60}m"
            else -> if (russian) "${s / 3600}ч" else "${s / 3600}h"
        }
    }

    fun approveIncident(id: String) = updateIncident(id) { evt, now ->
        val next = IncidentState.PENDING
        evt.copy(
            type = IncidentCotEvent.resolveCotType(evt.incident.priority, next),
            timeUtc = now,
            staleUtc = IncidentCotEvent.computeStaleUtc(now, next),
            incident = evt.incident.copy(
                state = next,
                updatedAtUtc = now,
                logs = evt.incident.logs + IncidentLogEntry(timeFmt.format(now), dispatcherCallsign, "Одобрен")
            )
        )
    }

    fun rejectIncident(id: String) = closeIncident(id, "Отклонён диспетчером")

    fun assignBestPatrol(id: String): String? {
        val patrol = units.values.firstOrNull { it.dispatchUnit.status == UnitStatus.PATROL }
            ?: units.values.firstOrNull { it.dispatchUnit.status != UnitStatus.INACTIVE }
            ?: return null
        assignUnit(id, patrol.uid)
        return resolveCallsign(patrol.uid)
    }

    fun assignUnit(id: String, unitUid: String) = updateIncident(id) { evt, now ->
        val assigned = (evt.incident.assignedUnits + unitUid).distinct()
        val nextState = if (evt.incident.state == IncidentState.UNVERIFIED || evt.incident.state == IncidentState.PENDING) {
            IncidentState.EN_ROUTE
        } else evt.incident.state
        evt.copy(
            type = IncidentCotEvent.resolveCotType(evt.incident.priority, nextState),
            timeUtc = now,
            staleUtc = IncidentCotEvent.computeStaleUtc(now, nextState),
            incident = evt.incident.copy(
                state = nextState,
                assignedUnits = assigned,
                updatedAtUtc = now,
                logs = evt.incident.logs + IncidentLogEntry(
                    timeFmt.format(now), dispatcherCallsign, "Назначен: ${resolveCallsign(unitUid)}"
                )
            )
        )
    }

    fun unassignUnit(id: String, unitUid: String) = updateIncident(id) { evt, now ->
        val remaining = evt.incident.assignedUnits.filterNot { it == unitUid }
        val nextState = if (remaining.isEmpty() && evt.incident.state != IncidentState.CLOSED) {
            IncidentState.PENDING
        } else evt.incident.state
        evt.copy(
            timeUtc = now,
            staleUtc = IncidentCotEvent.computeStaleUtc(now, nextState),
            incident = evt.incident.copy(
                state = nextState,
                assignedUnits = remaining,
                updatedAtUtc = now,
                logs = evt.incident.logs + IncidentLogEntry(
                    timeFmt.format(now), dispatcherCallsign, "Снят: ${resolveCallsign(unitUid)}"
                )
            )
        )
    }

    fun addNote(id: String, text: String) {
        if (text.isBlank()) return
        updateIncident(id) { evt, now ->
            evt.copy(
                timeUtc = now,
                incident = evt.incident.copy(
                    updatedAtUtc = now,
                    logs = evt.incident.logs + IncidentLogEntry(timeFmt.format(now), dispatcherCallsign, text.trim())
                )
            )
        }
    }

    fun closeIncident(id: String, reason: String = "Закрыт диспетчером") = updateIncident(id) { evt, now ->
        val next = IncidentState.CLOSED
        evt.copy(
            type = IncidentCotEvent.resolveCotType(evt.incident.priority, next),
            timeUtc = now,
            staleUtc = IncidentCotEvent.computeStaleUtc(now, next),
            incident = evt.incident.copy(
                state = next,
                updatedAtUtc = now,
                logs = evt.incident.logs + IncidentLogEntry(timeFmt.format(now), dispatcherCallsign, reason)
            )
        )
    }

    fun mergeDuplicate(primaryId: String, duplicateId: String): Boolean {
        val primary = incidents[primaryId] ?: return false
        val duplicate = incidents[duplicateId] ?: return false
        if (primaryId == duplicateId) return false
        val now = Instant.now()
        val (mergedPrimary, closedDup) = IncidentConflictResolver.mergeDuplicate(
            primary = primary,
            duplicate = duplicate,
            dispatcherCallsign = dispatcherCallsign,
            mergeTimeUtc = now
        )
        incidents[primaryId] = mergedPrimary
        incidents[duplicateId] = closedDup
        publish(mergedPrimary)
        publish(closedDup)
        emit()
        return true
    }

    private fun updateIncident(id: String, transform: (IncidentCotEvent, Instant) -> IncidentCotEvent) {
        val existing = incidents[id] ?: return
        val updated = transform(existing, Instant.now())
        incidents[id] = updated
        publish(updated)
        emit()
    }

    private fun publish(evt: IncidentCotEvent) {
        val xml = CotXmlSerializer.serializeIncidentEvent(evt, compactMesh = compactMesh)
        onPublishCot(xml)
    }

    private fun emit() {
        val snap = snapshot()
        for (l in listeners) l(snap)
    }
}

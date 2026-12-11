package com.takdispatch.takx

import com.takdispatch.core.logic.IncidentConflictResolver
import com.takdispatch.core.models.*
import com.takdispatch.core.xml.CotXmlSerializer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

enum class IncidentFilter {
    ALL, UNVERIFIED, UNASSIGNED, ASSIGNED, EMERGENCY, ARCHIVE
}

data class TakxSnapshot(
    val incidents: List<IncidentCotEvent>,
    val units: List<UnitCotEvent>,
    val filter: IncidentFilter,
    val selectedIncidentId: String?,
    val compactMesh: Boolean
) {
    val visibleIncidents: List<IncidentCotEvent>
        get() = incidents.filter { evt ->
            val inc = evt.incident
            when (filter) {
                IncidentFilter.ALL -> inc.state != IncidentState.CLOSED
                IncidentFilter.UNVERIFIED -> inc.state == IncidentState.UNVERIFIED
                IncidentFilter.UNASSIGNED -> inc.state != IncidentState.CLOSED && inc.assignedUnits.isEmpty()
                IncidentFilter.ASSIGNED -> inc.state != IncidentState.CLOSED && inc.assignedUnits.isNotEmpty()
                IncidentFilter.EMERGENCY -> inc.state != IncidentState.CLOSED && inc.priority == IncidentPriority.EMERGENCY
                IncidentFilter.ARCHIVE -> inc.state == IncidentState.CLOSED
            }
        }.sortedWith(
            compareByDescending<IncidentCotEvent> {
                when (it.incident.priority) {
                    IncidentPriority.EMERGENCY -> 3
                    IncidentPriority.URGENT -> 2
                    IncidentPriority.NORMAL -> 1
                }
            }.thenByDescending { it.incident.createdAtUtc }
        )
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
            val incoming = CotXmlSerializer.parseIncidentEvent(xml) ?: return
            val id = incoming.incident.id
            val existing = incidents[id]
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
        notes: String
    ): IncidentCotEvent {
        val id = "INC-${counter.incrementAndGet()}"
        val now = Instant.now()
        val state = IncidentState.PENDING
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

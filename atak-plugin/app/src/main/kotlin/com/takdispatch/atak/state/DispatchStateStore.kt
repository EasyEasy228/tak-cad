package com.takdispatch.atak.state

import com.takdispatch.core.logic.IncidentConflictResolver
import com.takdispatch.core.models.*
import com.takdispatch.core.xml.CotXmlSerializer
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

data class DispatchSnapshot(
    val myStatus: UnitStatus,
    val activeIncidentId: String?,
    val alertRadiusMeters: Int,
    val incidents: List<IncidentCotEvent>,
    val units: List<UnitCotEvent>
) {
    val activeIncident: IncidentCotEvent?
        get() = activeIncidentId?.let { id -> incidents.firstOrNull { it.incident.id == id } }

    val openIncidents: List<IncidentCotEvent>
        get() = incidents
            .filter { it.incident.state != IncidentState.CLOSED }
            .sortedWith(
                compareByDescending<IncidentCotEvent> { it.incident.priority.ordinal }
                    .thenByDescending { it.incident.createdAtUtc }
            )
}

class DispatchStateStore {

    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<(DispatchSnapshot) -> Unit>()
    private val remoteAssignedListeners = CopyOnWriteArrayList<(IncidentCotEvent) -> Unit>()
    private val remoteReleasedListeners = CopyOnWriteArrayList<(String, Boolean) -> Unit>() // (incidentId, wasClosed)
    private val incidentCounter = AtomicInteger((System.currentTimeMillis() % 900).toInt() + 100)

    private var myStatus: UnitStatus = UnitStatus.INACTIVE
    private var activeIncidentId: String? = null
    private var alertRadiusMeters: Int = DispatchUnit.DEFAULT_ALERT_RADIUS_METERS

    private val incidents = linkedMapOf<String, IncidentCotEvent>()
    private val units = linkedMapOf<String, UnitCotEvent>()

    fun addListener(listener: (DispatchSnapshot) -> Unit) {
        listeners.add(listener)
        listener(snapshot())
    }

    fun removeListener(listener: (DispatchSnapshot) -> Unit) {
        listeners.remove(listener)
    }

    fun snapshot(): DispatchSnapshot = synchronized(lock) {
        DispatchSnapshot(
            myStatus = myStatus,
            activeIncidentId = activeIncidentId,
            alertRadiusMeters = alertRadiusMeters,
            incidents = incidents.values.toList(),
            units = units.values.toList()
        )
    }

    fun buildLocalDispatchUnit(batteryPercent: Int?): DispatchUnit = synchronized(lock) {
        DispatchUnit(
            status = myStatus,
            incidentId = activeIncidentId,
            alertRadiusMeters = alertRadiusMeters,
            battery = batteryPercent
        )
    }

    /**
     * 1-tap toggle: INACTIVE <-> PATROL.
     * Returns true if status changed, false if currently ASSIGNED (UI should open active incident instead).
     */
    fun toggleInactivePatrol(): Boolean {
        val changed = synchronized(lock) {
            when (myStatus) {
                UnitStatus.INACTIVE -> {
                    myStatus = UnitStatus.PATROL
                    true
                }
                UnitStatus.PATROL -> {
                    myStatus = UnitStatus.INACTIVE
                    true
                }
                UnitStatus.ASSIGNED -> false
            }
        }
        if (changed) notifyListeners()
        return changed
    }

    fun nextIncidentId(): String = "INC-${incidentCounter.incrementAndGet()}"

    fun addRemoteAssignedListener(listener: (IncidentCotEvent) -> Unit) {
        remoteAssignedListeners.add(listener)
    }

    fun removeRemoteAssignedListener(listener: (IncidentCotEvent) -> Unit) {
        remoteAssignedListeners.remove(listener)
    }

    fun addRemoteReleasedListener(listener: (String, Boolean) -> Unit) {
        remoteReleasedListeners.add(listener)
    }

    fun removeRemoteReleasedListener(listener: (String, Boolean) -> Unit) {
        remoteReleasedListeners.remove(listener)
    }

    fun upsertRemoteIncident(evt: IncidentCotEvent, myUid: String) {
        val maxFuture = Instant.now().plusSeconds(300)
        val clampedEvt = if (evt.effectiveUpdatedAtUtc.isAfter(maxFuture)) {
            evt.copy(
                timeUtc = if (evt.timeUtc.isAfter(maxFuture)) maxFuture else evt.timeUtc,
                incident = evt.incident.copy(updatedAtUtc = maxFuture)
            )
        } else evt

        var newlyAssigned: IncidentCotEvent? = null
        var releasedInfo: Pair<String, Boolean>? = null
        synchronized(lock) {
            val id = clampedEvt.incident.id
            val existing = incidents[id]
            if (existing == null && incidents.size >= 500) {
                val oldestClosed = incidents.values
                    .filter { it.incident.state == IncidentState.CLOSED }
                    .minByOrNull { it.effectiveUpdatedAtUtc }
                if (oldestClosed != null) {
                    incidents.remove(oldestClosed.incident.id)
                } else {
                    return
                }
            }
            val wasMine = activeIncidentId == id
            val resolved = if (existing != null) {
                IncidentConflictResolver.resolve(existing, clampedEvt)
            } else {
                clampedEvt
            }
            incidents[id] = resolved

            // Auto-sync our unit status if dispatcher assigned, unassigned, or closed our incident
            if (resolved.incident.state == IncidentState.CLOSED && activeIncidentId == id) {
                activeIncidentId = null
                if (myStatus == UnitStatus.ASSIGNED) {
                    myStatus = UnitStatus.PATROL
                }
                releasedInfo = id to true
            } else if (wasMine && myUid.isNotBlank() && !resolved.incident.assignedUnits.contains(myUid)) {
                activeIncidentId = null
                if (myStatus == UnitStatus.ASSIGNED) {
                    myStatus = UnitStatus.PATROL
                }
                releasedInfo = id to false
            } else if (resolved.incident.state != IncidentState.CLOSED &&
                myUid.isNotBlank() &&
                resolved.incident.assignedUnits.contains(myUid)
            ) {
                activeIncidentId = id
                myStatus = UnitStatus.ASSIGNED
                if (!wasMine) {
                    newlyAssigned = resolved
                }
            }
        }
        notifyListeners()
        releasedInfo?.let { (relId, wasClosed) ->
            for (l in remoteReleasedListeners) l(relId, wasClosed)
        }
        newlyAssigned?.let { assigned ->
            for (l in remoteAssignedListeners) l(assigned)
        }
    }

    fun upsertRemoteUnit(evt: UnitCotEvent) {
        if (evt.uid.isBlank()) return
        synchronized(lock) {
            units[evt.uid] = evt
        }
        notifyListeners()
    }

    fun acceptIncident(incidentId: String, myUid: String, myCallsign: String, nowUtc: Instant = Instant.now()): IncidentCotEvent? {
        val updated = synchronized(lock) {
            val current = incidents[incidentId] ?: return null
            if (current.incident.state == IncidentState.CLOSED) return null

            val newUnits = (current.incident.assignedUnits + myUid).distinct()
            val newState = if (current.incident.state == IncidentState.ON_SCENE) {
                IncidentState.ON_SCENE
            } else {
                IncidentState.EN_ROUTE
            }
            val newLogs = current.incident.logs + IncidentLogEntry(
                time = CotXmlSerializer.formatUtc(nowUtc),
                unit = myCallsign,
                text = "Принял, выдвигаюсь"
            )
            val next = current.copy(
                type = IncidentCotEvent.resolveCotType(current.incident.priority, newState),
                timeUtc = nowUtc,
                startUtc = nowUtc,
                staleUtc = IncidentCotEvent.computeStaleUtc(nowUtc, newState),
                incident = current.incident.copy(
                    state = newState,
                    assignedUnits = newUnits,
                    updatedAtUtc = nowUtc,
                    logs = newLogs
                )
            )
            incidents[incidentId] = next
            activeIncidentId = incidentId
            myStatus = UnitStatus.ASSIGNED
            next
        }
        notifyListeners()
        return updated
    }

    fun markOnScene(incidentId: String, myCallsign: String, nowUtc: Instant = Instant.now()): IncidentCotEvent? {
        val updated = synchronized(lock) {
            val current = incidents[incidentId] ?: return null
            if (current.incident.state == IncidentState.CLOSED) return null
            val next = current.copy(
                timeUtc = nowUtc,
                startUtc = nowUtc,
                staleUtc = IncidentCotEvent.computeStaleUtc(nowUtc, IncidentState.ON_SCENE),
                incident = current.incident.copy(
                    state = IncidentState.ON_SCENE,
                    updatedAtUtc = nowUtc,
                    logs = current.incident.logs + IncidentLogEntry(
                        time = CotXmlSerializer.formatUtc(nowUtc),
                        unit = myCallsign,
                        text = "На месте"
                    )
                )
            )
            incidents[incidentId] = next
            next
        }
        notifyListeners()
        return updated
    }

    fun closeIncident(incidentId: String, myCallsign: String, nowUtc: Instant = Instant.now()): IncidentCotEvent? {
        val updated = synchronized(lock) {
            val current = incidents[incidentId] ?: return null
            val next = current.copy(
                type = IncidentCotEvent.TYPE_NORMAL,
                timeUtc = nowUtc,
                startUtc = nowUtc,
                staleUtc = IncidentCotEvent.computeStaleUtc(nowUtc, IncidentState.CLOSED),
                incident = current.incident.copy(
                    state = IncidentState.CLOSED,
                    updatedAtUtc = nowUtc,
                    logs = current.incident.logs + IncidentLogEntry(
                        time = CotXmlSerializer.formatUtc(nowUtc),
                        unit = myCallsign,
                        text = "Инцидент завершён"
                    )
                )
            )
            incidents[incidentId] = next
            if (activeIncidentId == incidentId) {
                activeIncidentId = null
                if (myStatus == UnitStatus.ASSIGNED) {
                    myStatus = UnitStatus.PATROL
                }
            }
            next
        }
        notifyListeners()
        return updated
    }

    fun addQuickReport(incidentId: String, myCallsign: String, text: String, nowUtc: Instant = Instant.now()): IncidentCotEvent? {
        val updated = synchronized(lock) {
            val current = incidents[incidentId] ?: return null
            val next = current.copy(
                timeUtc = nowUtc,
                startUtc = nowUtc,
                staleUtc = IncidentCotEvent.computeStaleUtc(nowUtc, current.incident.state),
                incident = current.incident.copy(
                    updatedAtUtc = nowUtc,
                    logs = current.incident.logs + IncidentLogEntry(
                        time = CotXmlSerializer.formatUtc(nowUtc),
                        unit = myCallsign,
                        text = text
                    )
                )
            )
            incidents[incidentId] = next
            next
        }
        notifyListeners()
        return updated
    }

    fun createFieldCall(
        category: String,
        priority: IncidentPriority,
        notes: String,
        creatorUid: String,
        creatorCallsign: String,
        point: GeoPoint,
        linkedUid: String? = null,
        nowUtc: Instant = Instant.now()
    ): IncidentCotEvent {
        val id = nextIncidentId()
        val initialState = if (priority == IncidentPriority.EMERGENCY) {
            IncidentState.PENDING
        } else {
            IncidentState.UNVERIFIED
        }
        val evt = IncidentCotEvent(
            uid = IncidentCotEvent.buildUid(id),
            type = IncidentCotEvent.resolveCotType(priority, initialState),
            timeUtc = nowUtc,
            startUtc = nowUtc,
            staleUtc = IncidentCotEvent.computeStaleUtc(nowUtc, initialState),
            how = "h-g-i-g-o",
            point = point,
            callsign = "$id: $category",
            incident = DispatchIncident(
                id = id,
                category = category,
                priority = priority,
                state = initialState,
                creatorUid = creatorUid,
                linkedUid = linkedUid,
                createdAtUtc = nowUtc,
                updatedAtUtc = nowUtc,
                notes = notes.ifBlank { null },
                logs = listOf(
                    IncidentLogEntry(
                        time = CotXmlSerializer.formatUtc(nowUtc),
                        unit = creatorCallsign,
                        text = "Создан вызов ($category)"
                    )
                )
            )
        )
        synchronized(lock) {
            incidents[id] = evt
        }
        notifyListeners()
        return evt
    }

    fun declineIncident(incidentId: String, myUid: String, myCallsign: String, nowUtc: Instant = Instant.now()): IncidentCotEvent? {
        val updated = synchronized(lock) {
            val current = incidents[incidentId] ?: return null
            val remaining = current.incident.assignedUnits.filter { it != myUid }
            val nextState = if (remaining.isEmpty() && current.incident.state != IncidentState.CLOSED) {
                IncidentState.PENDING
            } else {
                current.incident.state
            }
            val next = current.copy(
                timeUtc = nowUtc,
                startUtc = nowUtc,
                staleUtc = IncidentCotEvent.computeStaleUtc(nowUtc, nextState),
                incident = current.incident.copy(
                    state = nextState,
                    assignedUnits = remaining,
                    updatedAtUtc = nowUtc,
                    logs = current.incident.logs + IncidentLogEntry(
                        time = CotXmlSerializer.formatUtc(nowUtc),
                        unit = myCallsign,
                        text = "Отклонил вызов"
                    )
                )
            )
            incidents[incidentId] = next
            if (activeIncidentId == incidentId) {
                activeIncidentId = null
                if (myStatus == UnitStatus.ASSIGNED) {
                    myStatus = UnitStatus.PATROL
                }
            }
            next
        }
        notifyListeners()
        return updated
    }

    fun attachPhoto(incidentId: String, photo: IncidentPhoto, myCallsign: String, nowUtc: Instant = Instant.now()): IncidentCotEvent? {
        val updated = synchronized(lock) {
            val current = incidents[incidentId] ?: return null
            val merged = (current.incident.attachments + photo).distinctBy { it.localHash.ifBlank { it.url } }
            val next = current.copy(
                timeUtc = nowUtc,
                startUtc = nowUtc,
                staleUtc = IncidentCotEvent.computeStaleUtc(nowUtc, current.incident.state),
                incident = current.incident.copy(
                    updatedAtUtc = nowUtc,
                    attachments = merged,
                    logs = current.incident.logs + IncidentLogEntry(
                        time = CotXmlSerializer.formatUtc(nowUtc),
                        unit = myCallsign,
                        text = "Прикреплено фото (${photo.localHash})"
                    )
                )
            )
            incidents[incidentId] = next
            next
        }
        notifyListeners()
        return updated
    }

    fun updateIncidentLocation(incidentId: String, newPoint: GeoPoint, nowUtc: Instant = Instant.now()): IncidentCotEvent? {
        val updated = synchronized(lock) {
            val current = incidents[incidentId] ?: return null
            if (current.incident.state == IncidentState.CLOSED) return null
            val next = current.copy(
                timeUtc = nowUtc,
                startUtc = nowUtc,
                point = newPoint,
                incident = current.incident.copy(updatedAtUtc = nowUtc)
            )
            incidents[incidentId] = next
            next
        }
        notifyListeners()
        return updated
    }

    fun approveIncident(incidentId: String, dispatcherCallsign: String, nowUtc: Instant = Instant.now()): IncidentCotEvent? {
        val updated = synchronized(lock) {
            val current = incidents[incidentId] ?: return null
            val next = current.copy(
                timeUtc = nowUtc,
                startUtc = nowUtc,
                staleUtc = IncidentCotEvent.computeStaleUtc(nowUtc, IncidentState.PENDING),
                incident = current.incident.copy(
                    state = IncidentState.PENDING,
                    updatedAtUtc = nowUtc,
                    logs = current.incident.logs + IncidentLogEntry(
                        time = CotXmlSerializer.formatUtc(nowUtc),
                        unit = dispatcherCallsign,
                        text = "Подтверждено диспетчером"
                    )
                )
            )
            incidents[incidentId] = next
            next
        }
        notifyListeners()
        return updated
    }

    fun rejectIncident(incidentId: String, dispatcherCallsign: String, nowUtc: Instant = Instant.now()): IncidentCotEvent? {
        val updated = synchronized(lock) {
            val current = incidents[incidentId] ?: return null
            val next = current.copy(
                type = IncidentCotEvent.TYPE_NORMAL,
                timeUtc = nowUtc,
                startUtc = nowUtc,
                staleUtc = IncidentCotEvent.computeStaleUtc(nowUtc, IncidentState.CLOSED),
                incident = current.incident.copy(
                    state = IncidentState.CLOSED,
                    updatedAtUtc = nowUtc,
                    logs = current.incident.logs + IncidentLogEntry(
                        time = CotXmlSerializer.formatUtc(nowUtc),
                        unit = dispatcherCallsign,
                        text = "Отклонено диспетчером"
                    )
                )
            )
            incidents[incidentId] = next
            next
        }
        notifyListeners()
        return updated
    }

    fun mergeDuplicates(primaryId: String, duplicateId: String, dispatcherCallsign: String, nowUtc: Instant = Instant.now()): Pair<IncidentCotEvent, IncidentCotEvent>? {
        if (primaryId == duplicateId) return null
        val result = synchronized(lock) {
            val p = incidents[primaryId] ?: return null
            val d = incidents[duplicateId] ?: return null
            val merged = IncidentConflictResolver.mergeDuplicate(p, d, nowUtc, dispatcherCallsign)
            incidents[primaryId] = merged.primary
            incidents[duplicateId] = merged.closedDuplicate
            merged.primary to merged.closedDuplicate
        }
        notifyListeners()
        return result
    }

    fun triggerSos(
        creatorUid: String,
        callerCallsign: String,
        point: GeoPoint,
        nowUtc: Instant = Instant.now()
    ): IncidentCotEvent {
        val id = nextIncidentId()
        val sos = IncidentConflictResolver.createSosIncident(
            incidentId = id,
            creatorUid = creatorUid,
            callerCallsign = callerCallsign,
            point = point,
            nowUtc = nowUtc
        )
        synchronized(lock) {
            incidents[id] = sos
        }
        notifyListeners()
        return sos
    }

    private fun notifyListeners() {
        val snap = snapshot()
        for (l in listeners) {
            l(snap)
        }
    }
}

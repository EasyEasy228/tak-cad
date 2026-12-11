package com.takdispatch.core.logic

import com.takdispatch.core.models.*
import com.takdispatch.core.xml.CotXmlSerializer
import java.time.Instant

data class MergeDuplicateResult(
    val primary: IncidentCotEvent,
    val closedDuplicate: IncidentCotEvent
)

object IncidentConflictResolver {

    fun resolve(local: IncidentCotEvent, remote: IncidentCotEvent): IncidentCotEvent {
        require(local.incident.id == remote.incident.id) {
            "Cannot resolve conflict for different incident IDs."
        }

        val localTs = local.effectiveUpdatedAtUtc
        val remoteTs = remote.effectiveUpdatedAtUtc
        val skewSeconds = kotlin.math.abs(java.time.Duration.between(localTs, remoteTs).seconds)

        var winner: IncidentCotEvent
        var loser: IncidentCotEvent

        val isExplicitUnassign =
            remoteTs.isAfter(localTs) &&
            remote.incident.logs.size > local.incident.logs.size &&
            remote.incident.assignedUnits.size < local.incident.assignedUnits.size

        // Explicit Unassign / crew release always wins over stale assigned state
        if (isExplicitUnassign) {
            winner = remote
            loser = local
        } else if (skewSeconds <= 60L && remote.incident.state != local.incident.state) {
            if (remote.incident.state.ordinal > local.incident.state.ordinal) {
                winner = remote
                loser = local
            } else {
                winner = local
                loser = remote
            }
        } else if (skewSeconds <= 60L && remote.incident.logs.size != local.incident.logs.size) {
            if (remote.incident.logs.size > local.incident.logs.size) {
                winner = remote
                loser = local
            } else {
                winner = local
                loser = remote
            }
        } else {
            winner = if (remoteTs.isAfter(localTs)) remote else local
            loser = if (winner === remote) local else remote
        }

        if (remoteTs == localTs &&
            remote.incident.state == IncidentState.CLOSED &&
            local.incident.state != IncidentState.CLOSED
        ) {
            winner = remote
            loser = local
        }

        val mergedUnits = if (winner.incident.state == IncidentState.CLOSED ||
            isExplicitUnassign ||
            (winner.incident.state == IncidentState.PENDING && winner.incident.assignedUnits.isEmpty())
        ) {
            winner.incident.assignedUnits
        } else {
            (winner.incident.assignedUnits + loser.incident.assignedUnits).distinct()
        }

        val mergedAttachments = mergeAttachments(winner.incident.attachments, loser.incident.attachments)
        val mergedLogs = mergeLogs(winner.incident.logs, loser.incident.logs)
        val earliestCreated = if (winner.incident.createdAtUtc.isBefore(loser.incident.createdAtUtc)) {
            winner.incident.createdAtUtc
        } else {
            loser.incident.createdAtUtc
        }

        return winner.copy(
            medevac = winner.medevac ?: loser.medevac,
            incident = winner.incident.copy(
                assignedUnits = mergedUnits,
                createdAtUtc = earliestCreated,
                updatedAtUtc = winner.effectiveUpdatedAtUtc,
                attachments = mergedAttachments,
                logs = mergedLogs
            )
        )
    }

    fun mergeDuplicate(
        primary: IncidentCotEvent,
        duplicate: IncidentCotEvent,
        mergeTimeUtc: Instant,
        dispatcherCallsign: String
    ): MergeDuplicateResult {
        val mergedUnits = (primary.incident.assignedUnits + duplicate.incident.assignedUnits)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val mergedAttachments = mergeAttachments(primary.incident.attachments, duplicate.incident.attachments)
        val mergedLogs = mergeLogs(primary.incident.logs, duplicate.incident.logs) + IncidentLogEntry(
            time = CotXmlSerializer.formatUtc(mergeTimeUtc),
            unit = dispatcherCallsign,
            text = "Объединён с дублем ${duplicate.incident.id}"
        )

        val higherPriority = if (duplicate.incident.priority.ordinal > primary.incident.priority.ordinal) {
            duplicate.incident.priority
        } else {
            primary.incident.priority
        }

        val updatedPrimary = primary.copy(
            type = IncidentCotEvent.resolveCotType(higherPriority, primary.incident.state),
            timeUtc = mergeTimeUtc,
            startUtc = mergeTimeUtc,
            staleUtc = IncidentCotEvent.computeStaleUtc(mergeTimeUtc, primary.incident.state),
            medevac = primary.medevac ?: duplicate.medevac,
            incident = primary.incident.copy(
                priority = higherPriority,
                linkedUid = primary.incident.linkedUid ?: duplicate.incident.linkedUid,
                assignedUnits = mergedUnits,
                updatedAtUtc = mergeTimeUtc,
                attachments = mergedAttachments,
                logs = mergedLogs
            )
        )

        val closedDuplicate = duplicate.copy(
            type = IncidentCotEvent.TYPE_NORMAL,
            timeUtc = mergeTimeUtc,
            startUtc = mergeTimeUtc,
            staleUtc = IncidentCotEvent.computeStaleUtc(mergeTimeUtc, IncidentState.CLOSED),
            medevac = null,
            incident = duplicate.incident.copy(
                state = IncidentState.CLOSED,
                assignedUnits = emptyList(),
                updatedAtUtc = mergeTimeUtc,
                notes = "Дубль ${primary.incident.id}",
                logs = duplicate.incident.logs + IncidentLogEntry(
                    time = CotXmlSerializer.formatUtc(mergeTimeUtc),
                    unit = dispatcherCallsign,
                    text = "Закрыт как дубль ${primary.incident.id}"
                )
            )
        )

        return MergeDuplicateResult(updatedPrimary, closedDuplicate)
    }

    fun createSosIncident(
        incidentId: String,
        creatorUid: String,
        callerCallsign: String,
        point: GeoPoint,
        nowUtc: Instant,
        freq: String? = null,
        notes: String? = null
    ): IncidentCotEvent {
        return IncidentCotEvent(
            uid = IncidentCotEvent.buildUid(incidentId),
            type = IncidentCotEvent.TYPE_EMERGENCY,
            timeUtc = nowUtc,
            startUtc = nowUtc,
            staleUtc = IncidentCotEvent.computeStaleUtc(nowUtc, IncidentState.PENDING),
            how = "h-g-i-g-o",
            point = point,
            callsign = "$incidentId: SOS $callerCallsign",
            incident = DispatchIncident(
                id = incidentId,
                category = "MEDEVAC",
                priority = IncidentPriority.EMERGENCY,
                state = IncidentState.PENDING, // SOS skips UNVERIFIED
                creatorUid = creatorUid,
                linkedUid = creatorUid,
                createdAtUtc = nowUtc,
                updatedAtUtc = nowUtc,
                notes = notes ?: "SOS от $callerCallsign",
                logs = listOf(
                    IncidentLogEntry(
                        time = CotXmlSerializer.formatUtc(nowUtc),
                        unit = callerCallsign,
                        text = "Активирован SOS"
                    )
                )
            ),
            medevac = MedevacData(
                title = "SOS $callerCallsign",
                freq = freq,
                urgent = 1
            )
        )
    }

    private fun mergeAttachments(first: List<IncidentPhoto>, second: List<IncidentPhoto>): List<IncidentPhoto> {
        val seen = linkedSetOf<String>()
        val result = mutableListOf<IncidentPhoto>()
        for (p in first + second) {
            val key = p.localHash.ifBlank { p.url }
            if (seen.add(key)) result.add(p)
        }
        return result
    }

    private fun mergeLogs(first: List<IncidentLogEntry>, second: List<IncidentLogEntry>): List<IncidentLogEntry> {
        val seen = linkedSetOf<String>()
        val result = mutableListOf<IncidentLogEntry>()
        for (entry in first + second) {
            val key = "${entry.time}|${entry.unit}|${entry.text}"
            if (seen.add(key)) result.add(entry)
        }
        return result
    }
}

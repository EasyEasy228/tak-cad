package com.takdispatch.atak.state

import com.takdispatch.core.models.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class DispatchStateStoreTest {

    @Test
    fun toggleStatusSwitchesInactiveAndPatrolButNotAssigned() {
        val store = DispatchStateStore()
        assertEquals(UnitStatus.INACTIVE, store.snapshot().myStatus)

        assertTrue(store.toggleInactivePatrol())
        assertEquals(UnitStatus.PATROL, store.snapshot().myStatus)

        assertTrue(store.toggleInactivePatrol())
        assertEquals(UnitStatus.INACTIVE, store.snapshot().myStatus)
    }

    @Test
    fun fullFighterIncidentLifecycle_AcceptOnSceneReportClose() {
        val store = DispatchStateStore()
        store.toggleInactivePatrol() // -> PATROL
        val t0 = Instant.parse("2026-11-24T05:00:00Z")

        val created = store.createFieldCall(
            category = "CONTACT",
            priority = IncidentPriority.URGENT,
            notes = "Движение в секторе 4",
            creatorUid = "ANDROID-1",
            creatorCallsign = "ALPHA-1",
            point = GeoPoint(59.88, 30.99),
            nowUtc = t0
        )
        assertEquals(IncidentState.UNVERIFIED, created.incident.state)

        val accepted = store.acceptIncident(created.incident.id, "ANDROID-1", "ALPHA-1", t0.plusSeconds(10))
        assertNotNull(accepted)
        assertEquals(IncidentState.EN_ROUTE, accepted!!.incident.state)
        assertEquals(UnitStatus.ASSIGNED, store.snapshot().myStatus)
        assertFalse(store.toggleInactivePatrol()) // cannot 1-tap toggle while ASSIGNED

        val onScene = store.markOnScene(created.incident.id, "ALPHA-1", t0.plusSeconds(60))
        assertEquals(IncidentState.ON_SCENE, onScene!!.incident.state)

        val reported = store.addQuickReport(created.incident.id, "ALPHA-1", "ЧИСТО", t0.plusSeconds(90))
        assertTrue(reported!!.incident.logs.any { it.text == "ЧИСТО" })

        val closed = store.closeIncident(created.incident.id, "ALPHA-1", t0.plusSeconds(120))
        assertEquals(IncidentState.CLOSED, closed!!.incident.state)
        assertEquals(UnitStatus.PATROL, store.snapshot().myStatus)
        assertNull(store.snapshot().activeIncidentId)
    }

    @Test
    fun sosCreatesEmergencyPendingIncidentWithMedevac() {
        val store = DispatchStateStore()
        val sos = store.triggerSos(
            creatorUid = "ANDROID-99",
            callerCallsign = "BRAVO-9",
            point = GeoPoint(59.9, 30.3),
            nowUtc = Instant.parse("2026-11-24T06:00:00Z")
        )
        assertEquals(IncidentPriority.EMERGENCY, sos.incident.priority)
        assertEquals(IncidentState.PENDING, sos.incident.state)
        assertEquals(IncidentCotEvent.TYPE_EMERGENCY, sos.type)
        assertNotNull(sos.medevac)
        assertEquals("SOS BRAVO-9", sos.medevac!!.title)
    }
}

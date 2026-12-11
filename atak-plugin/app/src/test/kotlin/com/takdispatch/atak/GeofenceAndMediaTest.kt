package com.takdispatch.atak

import com.takdispatch.atak.geo.GeofenceEvent
import com.takdispatch.atak.geo.GeofenceMonitor
import com.takdispatch.atak.media.PhotoCompressor
import com.takdispatch.atak.state.DispatchStateStore
import com.takdispatch.core.models.GeoPoint
import com.takdispatch.core.models.IncidentPriority
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class GeofenceAndMediaTest {

    @Test
    fun photoCompressorScalesLargeImageToMax1024KeepingAspectRatio() {
        val (w, h) = PhotoCompressor.computeTargetDimensions(4000, 3000)
        assertEquals(1024, w)
        assertEquals(768, h)

        val (sw, sh) = PhotoCompressor.computeTargetDimensions(800, 600)
        assertEquals(800, sw)
        assertEquals(600, sh)
    }

    @Test
    fun photoCompressorSha256IsDeterministic16HexChars() {
        val h1 = PhotoCompressor.sha256ShortHex("tak-dispatch-photo".toByteArray())
        val h2 = PhotoCompressor.sha256ShortHex("tak-dispatch-photo".toByteArray())
        assertEquals(16, h1.length)
        assertEquals(h1, h2)
    }

    @Test
    fun geofenceTriggersAutoOnSceneWithin50Meters() {
        val store = DispatchStateStore()
        val monitor = GeofenceMonitor()
        val incPoint = GeoPoint(59.8800, 30.9900)
        val created = store.createFieldCall("PATROL", IncidentPriority.NORMAL, "Test", "U1", "ALPHA-1", incPoint, nowUtc = Instant.now())
        store.acceptIncident(created.incident.id, "U1", "ALPHA-1")

        // ~11m north of incident
        val nearPoint = GeoPoint(59.8801, 30.9900)
        val events = monitor.evaluate(nearPoint, "U1", store.snapshot())
        assertEquals(1, events.size)
        assertTrue(events[0] is GeofenceEvent.AutoOnScene)
    }

    @Test
    fun geofenceWarnsFreePatrolWithin200MetersOnceUntilLeaving250Meters() {
        val store = DispatchStateStore()
        store.toggleInactivePatrol() // -> PATROL
        val monitor = GeofenceMonitor()

        val incPoint = GeoPoint(59.8800, 30.9900)
        store.createFieldCall("CONTACT", IncidentPriority.URGENT, "Foreign call", "OTHER-UNIT", "BRAVO-1", incPoint, nowUtc = Instant.now())

        // ~111m away -> should warn once
        val within200m = GeoPoint(59.8810, 30.9900)
        val first = monitor.evaluate(within200m, "MY-UNIT", store.snapshot())
        assertEquals(1, first.size)
        assertTrue(first[0] is GeofenceEvent.PatrolPerimeterWarning)

        // Second check still inside 200m -> no duplicate spam
        val second = monitor.evaluate(within200m, "MY-UNIT", store.snapshot())
        assertTrue(second.isEmpty())

        // Move >250m away (~333m) and re-enter -> warns again
        val outside250m = GeoPoint(59.8830, 30.9900)
        assertTrue(monitor.evaluate(outside250m, "MY-UNIT", store.snapshot()).isEmpty())
        val reenter = monitor.evaluate(within200m, "MY-UNIT", store.snapshot())
        assertEquals(1, reenter.size)
    }
}

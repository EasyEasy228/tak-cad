package com.takdispatch.core

import com.takdispatch.core.logic.IncidentConflictResolver
import com.takdispatch.core.models.*
import com.takdispatch.core.xml.CotXmlSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import kotlin.test.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.time.Duration
import java.time.Instant

class CotProtocolParityTest {

    private fun loadFixture(fileName: String): String {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            val candidate = File(dir, "docs/fixtures/$fileName")
            if (candidate.isFile) return candidate.readText(Charsets.UTF_8)
            dir = dir.parentFile
        }
        error("Fixture not found: $fileName")
    }

    @Test
    fun unitStatusFixtureParsesAndRoundTrips() {
        val xml = loadFixture("unit_status_patrol.xml")
        val parsed = assertNotNull(CotXmlSerializer.parseUnitEvent(xml))

        assertEquals("ANDROID-111", parsed.uid)
        assertEquals("a-f-G-U-C", parsed.type)
        assertEquals("ALPHA-1", parsed.callsign)
        assertEquals(59.8810, parsed.point.lat, 1e-4)
        assertEquals(30.9915, parsed.point.lon, 1e-4)
        assertEquals(UnitStatus.PATROL, parsed.dispatchUnit.status)
        assertEquals("INC-104", parsed.dispatchUnit.incidentId)
        assertEquals(1500, parsed.dispatchUnit.alertRadiusMeters)
        assertEquals(84, parsed.dispatchUnit.battery)

        val reparsed = assertNotNull(CotXmlSerializer.parseUnitEvent(CotXmlSerializer.serializeUnitEvent(parsed)))
        assertEquals(parsed.uid, reparsed.uid)
        assertEquals(parsed.callsign, reparsed.callsign)
        assertEquals(parsed.dispatchUnit, reparsed.dispatchUnit)
    }

    @Test
    fun attachDispatchUnitPreservesUnrelatedDetailTags() {
        val xml = loadFixture("unit_status_patrol.xml")
        val updated = CotXmlSerializer.attachDispatchUnitToEventXml(
            xml,
            DispatchUnit(
                status = UnitStatus.ASSIGNED,
                incidentId = "INC-999",
                alertRadiusMeters = 2000,
                battery = 71
            )
        )

        assertTrue(updated.contains("__group"))
        assertTrue(updated.contains("Cyan"))
        assertTrue(updated.contains("<status"))

        val parsed = assertNotNull(CotXmlSerializer.parseUnitEvent(updated))
        assertEquals(UnitStatus.ASSIGNED, parsed.dispatchUnit.status)
        assertEquals("INC-999", parsed.dispatchUnit.incidentId)
        assertEquals(2000, parsed.dispatchUnit.alertRadiusMeters)
        assertEquals(71, parsed.dispatchUnit.battery)
    }

    @Test
    fun normalIncidentFixtureHandlesEscapingLegacyLogTimeAndUnknownTags() {
        val xml = loadFixture("incident_normal.xml")
        val parsed = assertNotNull(CotXmlSerializer.parseIncidentEvent(xml))

        assertEquals("DISPATCH-INC-101", parsed.uid)
        assertEquals(IncidentCotEvent.TYPE_NORMAL, parsed.type)
        assertEquals("INC-101", parsed.incident.id)
        assertEquals(IncidentPriority.NORMAL, parsed.incident.priority)
        assertEquals(IncidentState.UNVERIFIED, parsed.incident.state)
        assertEquals("Сектор A & B <север> \"ворота\"", parsed.incident.notes)
        assertNull(parsed.incident.updatedAtUtc)
        assertTrue(parsed.incident.assignedUnits.isEmpty())
        assertEquals(1, parsed.incident.logs.size)
        assertEquals("01:10:05", parsed.incident.logs[0].time)
        assertEquals("Замечено движение у КПП & забора", parsed.incident.logs[0].text)

        val roundTrip = assertNotNull(CotXmlSerializer.parseIncidentEvent(CotXmlSerializer.serializeIncidentEvent(parsed)))
        assertEquals(parsed.incident.notes, roundTrip.incident.notes)
        assertEquals(parsed.incident.logs[0].text, roundTrip.incident.logs[0].text)
    }

    @Test
    fun emergencyMedevacFixtureParsesAndRoundTripsCompletely() {
        val xml = loadFixture("incident_emergency_medevac.xml")
        val parsed = assertNotNull(CotXmlSerializer.parseIncidentEvent(xml))

        assertEquals("DISPATCH-INC-104", parsed.uid)
        assertEquals(IncidentCotEvent.TYPE_EMERGENCY, parsed.type)
        assertEquals("INC-104", parsed.incident.id)
        assertEquals("MEDEVAC", parsed.incident.category)
        assertEquals(IncidentPriority.EMERGENCY, parsed.incident.priority)
        assertEquals(IncidentState.EN_ROUTE, parsed.incident.state)
        assertEquals("ANDROID-67890", parsed.incident.linkedUid)
        assertEquals(listOf("ANDROID-111", "ANDROID-222"), parsed.incident.assignedUnits)
        assertEquals(1, parsed.incident.attachments.size)
        assertEquals("a1b2c3d4", parsed.incident.attachments[0].localHash)
        assertNotNull(parsed.medevac)
        assertEquals("SOS ALPHA-2", parsed.medevac!!.title)
        assertEquals("145.500", parsed.medevac!!.freq)

        val roundTrip = assertNotNull(CotXmlSerializer.parseIncidentEvent(CotXmlSerializer.serializeIncidentEvent(parsed)))
        assertEquals(parsed.incident.assignedUnits, roundTrip.incident.assignedUnits)
        assertEquals(parsed.medevac!!.title, roundTrip.medevac!!.title)
        assertEquals(parsed.medevac!!.freq, roundTrip.medevac!!.freq)
    }

    @Test
    fun closedIncidentFixtureHasShortStaleTtl() {
        val xml = loadFixture("incident_closed.xml")
        val parsed = assertNotNull(CotXmlSerializer.parseIncidentEvent(xml))

        assertEquals(IncidentState.CLOSED, parsed.incident.state)
        assertEquals(Duration.ofMinutes(5), Duration.between(parsed.timeUtc, parsed.staleUtc))
        assertEquals(2, parsed.incident.logs.size)
    }

    @Test
    fun createSosIncidentSkipsUnverifiedAndBuildsMedevac() {
        val now = Instant.parse("2026-11-24T05:00:00Z")
        val sos = IncidentConflictResolver.createSosIncident(
            incidentId = "INC-777",
            creatorUid = "ANDROID-77",
            callerCallsign = "DELTA-7",
            point = GeoPoint(lat = 59.9, lon = 30.3, hae = 20.0),
            nowUtc = now,
            freq = "145.500"
        )

        assertEquals("DISPATCH-INC-777", sos.uid)
        assertEquals(IncidentCotEvent.TYPE_EMERGENCY, sos.type)
        assertEquals(IncidentPriority.EMERGENCY, sos.incident.priority)
        assertEquals(IncidentState.PENDING, sos.incident.state)
        assertEquals("ANDROID-77", sos.incident.linkedUid)
        assertEquals("SOS DELTA-7", sos.medevac?.title)

        val reparsed = assertNotNull(CotXmlSerializer.parseIncidentEvent(CotXmlSerializer.serializeIncidentEvent(sos)))
        assertEquals(IncidentState.PENDING, reparsed.incident.state)
        assertNotNull(reparsed.medevac)
    }

    @Test
    fun conflictResolverPicksNewerTimestampAndUnionsLogsAndPhotos() {
        val local = CotXmlSerializer.parseIncidentEvent(loadFixture("incident_emergency_medevac.xml"))!!
        val remoteBase = CotXmlSerializer.parseIncidentEvent(loadFixture("incident_closed.xml"))!!
        val remote = remoteBase.copy(
            incident = remoteBase.incident.copy(
                attachments = remoteBase.incident.attachments + IncidentPhoto(
                    url = "https://takserver/files/inc104_2.jpg",
                    localHash = "deadbeef"
                )
            )
        )

        val resolved = IncidentConflictResolver.resolve(local, remote)
        assertEquals(IncidentState.CLOSED, resolved.incident.state)
        assertEquals(2, resolved.incident.attachments.size)
        assertEquals(2, resolved.incident.logs.size)
        assertNotNull(resolved.medevac)
    }

    @Test
    fun mergeDuplicateCombinesUnitsLogsPhotosAndClosesDuplicate() {
        val primaryBase = CotXmlSerializer.parseIncidentEvent(loadFixture("incident_normal.xml"))!!
        val primary = primaryBase.copy(
            incident = primaryBase.incident.copy(assignedUnits = listOf("ANDROID-111"))
        )
        val dup = CotXmlSerializer.parseIncidentEvent(loadFixture("incident_emergency_medevac.xml"))!!

        val mergeTime = Instant.parse("2026-11-24T04:00:00Z")
        val (updatedPrimary, closedDup) = IncidentConflictResolver.mergeDuplicate(primary, dup, mergeTime, "DISP-1")

        assertEquals(IncidentPriority.EMERGENCY, updatedPrimary.incident.priority)
        assertEquals(listOf("ANDROID-111", "ANDROID-222"), updatedPrimary.incident.assignedUnits)
        assertEquals(1, updatedPrimary.incident.attachments.size)
        assertTrue(updatedPrimary.incident.logs.any { it.text.contains("INC-104") })

        assertEquals(IncidentState.CLOSED, closedDup.incident.state)
        assertTrue(closedDup.incident.assignedUnits.isEmpty())
        assertEquals(Duration.ofMinutes(5), Duration.between(closedDup.timeUtc, closedDup.staleUtc))
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "not xml", "<event><detail></detail></event>"])
    fun invalidOrUnrelatedXmlReturnsNullWithoutThrowing(xml: String) {
        assertNull(CotXmlSerializer.parseIncidentEvent(xml))
        assertNull(CotXmlSerializer.parseUnitEvent(xml))
    }
}

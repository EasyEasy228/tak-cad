using System;
using System.IO;
using System.Linq;
using System.Xml.Linq;
using TakDispatch.Core.Logic;
using TakDispatch.Core.Models;
using TakDispatch.Core.Xml;
using Xunit;

namespace TakDispatch.Core.Tests
{
    public class CotProtocolParityTests
    {
        private static string LoadFixture(string fileName)
        {
            var dir = new DirectoryInfo(AppContext.BaseDirectory);
            while (dir != null)
            {
                var candidate = Path.Combine(dir.FullName, "docs", "fixtures", fileName);
                if (File.Exists(candidate))
                    return File.ReadAllText(candidate);
                dir = dir.Parent;
            }
            throw new FileNotFoundException($"Fixture not found: {fileName}");
        }

        [Fact]
        public void UnitStatusFixture_ParsesAndRoundTrips()
        {
            var xml = LoadFixture("unit_status_patrol.xml");
            var parsed = CotXmlSerializer.ParseUnitEvent(xml);

            Assert.NotNull(parsed);
            Assert.Equal("ANDROID-111", parsed!.Uid);
            Assert.Equal("a-f-G-U-C", parsed.Type);
            Assert.Equal("ALPHA-1", parsed.Callsign);
            Assert.Equal(59.8810, parsed.Point.Lat, 4);
            Assert.Equal(30.9915, parsed.Point.Lon, 4);
            Assert.Equal(UnitStatus.Patrol, parsed.DispatchUnit.Status);
            Assert.Equal("INC-104", parsed.DispatchUnit.IncidentId);
            Assert.Equal(1500, parsed.DispatchUnit.AlertRadiusMeters);
            Assert.Equal(84, parsed.DispatchUnit.Battery);

            var serialized = CotXmlSerializer.SerializeUnitEvent(parsed);
            var reparsed = CotXmlSerializer.ParseUnitEvent(serialized);
            Assert.NotNull(reparsed);
            Assert.Equal(parsed.Uid, reparsed!.Uid);
            Assert.Equal(parsed.Callsign, reparsed.Callsign);
            Assert.Equal(parsed.DispatchUnit.Status, reparsed.DispatchUnit.Status);
            Assert.Equal(parsed.DispatchUnit.IncidentId, reparsed.DispatchUnit.IncidentId);
            Assert.Equal(parsed.DispatchUnit.AlertRadiusMeters, reparsed.DispatchUnit.AlertRadiusMeters);
            Assert.Equal(parsed.DispatchUnit.Battery, reparsed.DispatchUnit.Battery);
        }

        [Fact]
        public void AttachDispatchUnit_PreservesUnrelatedDetailTags()
        {
            var xml = LoadFixture("unit_status_patrol.xml");
            var updatedXml = CotXmlSerializer.AttachDispatchUnitToEventXml(xml, new DispatchUnit
            {
                Status = UnitStatus.Assigned,
                IncidentId = "INC-999",
                AlertRadiusMeters = 2000,
                Battery = 71
            });

            var doc = XDocument.Parse(updatedXml);
            var detail = doc.Root!.Element("detail")!;
            Assert.NotNull(detail.Element("__group"));
            Assert.Equal("Cyan", (string?)detail.Element("__group")!.Attribute("name"));
            Assert.NotNull(detail.Element("status"));
            Assert.Single(detail.Elements("dispatch_unit"));

            var parsed = CotXmlSerializer.ParseUnitEvent(updatedXml)!;
            Assert.Equal(UnitStatus.Assigned, parsed.DispatchUnit.Status);
            Assert.Equal("INC-999", parsed.DispatchUnit.IncidentId);
            Assert.Equal(2000, parsed.DispatchUnit.AlertRadiusMeters);
            Assert.Equal(71, parsed.DispatchUnit.Battery);
        }

        [Fact]
        public void NormalIncidentFixture_HandlesEscapingLegacyLogTimeAndUnknownTags()
        {
            var xml = LoadFixture("incident_normal.xml");
            var parsed = CotXmlSerializer.ParseIncidentEvent(xml);

            Assert.NotNull(parsed);
            Assert.Equal("DISPATCH-INC-101", parsed!.Uid);
            Assert.Equal(IncidentCotEvent.TypeNormal, parsed.Type);
            Assert.Equal("INC-101", parsed.Incident.Id);
            Assert.Equal(IncidentPriority.Normal, parsed.Incident.Priority);
            Assert.Equal(IncidentState.Unverified, parsed.Incident.State);
            Assert.Equal("Сектор A & B <север> \"ворота\"", parsed.Incident.Notes);
            Assert.Null(parsed.Incident.UpdatedAtUtc);
            Assert.Empty(parsed.Incident.AssignedUnits);
            Assert.Single(parsed.Incident.Logs);
            Assert.Equal("01:10:05", parsed.Incident.Logs[0].Time);
            Assert.Equal("Замечено движение у КПП & забора", parsed.Incident.Logs[0].Text);

            var roundTrip = CotXmlSerializer.ParseIncidentEvent(CotXmlSerializer.SerializeIncidentEvent(parsed));
            Assert.NotNull(roundTrip);
            Assert.Equal(parsed.Incident.Notes, roundTrip!.Incident.Notes);
            Assert.Equal(parsed.Incident.Logs[0].Text, roundTrip.Incident.Logs[0].Text);
        }

        [Fact]
        public void EmergencyMedevacFixture_ParsesAndRoundTripsCompletely()
        {
            var xml = LoadFixture("incident_emergency_medevac.xml");
            var parsed = CotXmlSerializer.ParseIncidentEvent(xml);

            Assert.NotNull(parsed);
            Assert.Equal("DISPATCH-INC-104", parsed!.Uid);
            Assert.Equal(IncidentCotEvent.TypeEmergency, parsed.Type);
            Assert.Equal("INC-104", parsed.Incident.Id);
            Assert.Equal("MEDEVAC", parsed.Incident.Category);
            Assert.Equal(IncidentPriority.Emergency, parsed.Incident.Priority);
            Assert.Equal(IncidentState.EnRoute, parsed.Incident.State);
            Assert.Equal("ANDROID-67890", parsed.Incident.LinkedUid);
            Assert.Equal(new[] { "ANDROID-111", "ANDROID-222" }, parsed.Incident.AssignedUnits);
            Assert.Single(parsed.Incident.Attachments);
            Assert.Equal("a1b2c3d4", parsed.Incident.Attachments[0].LocalHash);
            Assert.Single(parsed.Incident.Logs);
            Assert.NotNull(parsed.Medevac);
            Assert.Equal("SOS ALPHA-2", parsed.Medevac!.Title);
            Assert.Equal("145.500", parsed.Medevac.Freq);
            Assert.Equal(1, parsed.Medevac.Urgent);

            var roundTrip = CotXmlSerializer.ParseIncidentEvent(CotXmlSerializer.SerializeIncidentEvent(parsed));
            Assert.NotNull(roundTrip);
            Assert.Equal(parsed.Incident.AssignedUnits, roundTrip!.Incident.AssignedUnits);
            Assert.Equal(parsed.Medevac.Title, roundTrip.Medevac!.Title);
            Assert.Equal(parsed.Medevac.Freq, roundTrip.Medevac.Freq);
        }

        [Fact]
        public void ClosedIncidentFixture_HasShortStaleTtl()
        {
            var xml = LoadFixture("incident_closed.xml");
            var parsed = CotXmlSerializer.ParseIncidentEvent(xml);

            Assert.NotNull(parsed);
            Assert.Equal(IncidentState.Closed, parsed!.Incident.State);
            Assert.Equal(TimeSpan.FromMinutes(5), parsed.StaleUtc - parsed.TimeUtc);
            Assert.Equal(2, parsed.Incident.Logs.Count);
        }

        [Fact]
        public void CreateSosIncident_SkipsUnverifiedAndBuildsMedevac()
        {
            var now = new DateTimeOffset(2026, 11, 24, 5, 0, 0, TimeSpan.Zero);
            var sos = IncidentConflictResolver.CreateSosIncident(
                "INC-777", "ANDROID-77", "DELTA-7",
                new GeoPoint { Lat = 59.9, Lon = 30.3, Hae = 20.0 },
                now, freq: "145.500");

            Assert.Equal("DISPATCH-INC-777", sos.Uid);
            Assert.Equal(IncidentCotEvent.TypeEmergency, sos.Type);
            Assert.Equal(IncidentPriority.Emergency, sos.Incident.Priority);
            Assert.Equal(IncidentState.Pending, sos.Incident.State);
            Assert.Equal("ANDROID-77", sos.Incident.LinkedUid);
            Assert.NotNull(sos.Medevac);
            Assert.Equal("SOS DELTA-7", sos.Medevac!.Title);

            var reparsed = CotXmlSerializer.ParseIncidentEvent(CotXmlSerializer.SerializeIncidentEvent(sos));
            Assert.NotNull(reparsed);
            Assert.Equal(IncidentState.Pending, reparsed!.Incident.State);
            Assert.NotNull(reparsed.Medevac);
        }

        [Fact]
        public void ConflictResolver_PicksNewerTimestampAndUnionsLogsAndPhotos()
        {
            var local = CotXmlSerializer.ParseIncidentEvent(LoadFixture("incident_emergency_medevac.xml"))!;
            var remote = CotXmlSerializer.ParseIncidentEvent(LoadFixture("incident_closed.xml"))!;
            remote.Incident.Attachments.Add(new IncidentPhoto { Url = "https://takserver/files/inc104_2.jpg", LocalHash = "deadbeef" });

            var resolved = IncidentConflictResolver.Resolve(local, remote);
            Assert.Equal(IncidentState.Closed, resolved.Incident.State);
            Assert.Equal(2, resolved.Incident.Attachments.Count);
            Assert.Equal(2, resolved.Incident.Logs.Count);
            Assert.NotNull(resolved.Medevac);
        }

        [Fact]
        public void MergeDuplicate_CombinesUnitsLogsPhotosAndClosesDuplicate()
        {
            var primary = CotXmlSerializer.ParseIncidentEvent(LoadFixture("incident_normal.xml"))!;
            primary.Incident.AssignedUnits.Add("ANDROID-111");
            var dup = CotXmlSerializer.ParseIncidentEvent(LoadFixture("incident_emergency_medevac.xml"))!;

            var mergeTime = new DateTimeOffset(2026, 11, 24, 4, 0, 0, TimeSpan.Zero);
            var (updatedPrimary, closedDup) = IncidentConflictResolver.MergeDuplicate(primary, dup, mergeTime, "DISP-1");

            Assert.Equal(IncidentPriority.Emergency, updatedPrimary.Incident.Priority);
            Assert.Equal(new[] { "ANDROID-111", "ANDROID-222" }, updatedPrimary.Incident.AssignedUnits);
            Assert.Single(updatedPrimary.Incident.Attachments);
            Assert.Contains(updatedPrimary.Incident.Logs, l => l.Text.Contains("INC-104"));

            Assert.Equal(IncidentState.Closed, closedDup.Incident.State);
            Assert.Empty(closedDup.Incident.AssignedUnits);
            Assert.Equal(TimeSpan.FromMinutes(5), closedDup.StaleUtc - closedDup.TimeUtc);
        }

        [Theory]
        [InlineData("")]
        [InlineData("not xml")]
        [InlineData("<event><detail></detail></event>")]
        public void InvalidOrUnrelatedXml_ReturnsNullWithoutThrowing(string xml)
        {
            Assert.Null(CotXmlSerializer.ParseIncidentEvent(xml));
            Assert.Null(CotXmlSerializer.ParseUnitEvent(xml));
        }
    }
}

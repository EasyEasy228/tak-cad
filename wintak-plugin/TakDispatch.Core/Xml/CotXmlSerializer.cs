using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Xml;
using System.Xml.Linq;
using TakDispatch.Core.Models;

namespace TakDispatch.Core.Xml
{
    public static class CotXmlSerializer
    {
        private const string IsoUtcFormat = "yyyy-MM-dd'T'HH:mm:ss'Z'";

        private static readonly HashSet<string> KnownMedevacAttrs = new HashSet<string>(StringComparer.Ordinal)
        {
            "title", "freq", "urgent", "priority", "routine",
            "equipment_none", "security", "hlz_marking", "terrain_none"
        };

        public static string FormatUtc(DateTimeOffset dt) =>
            dt.ToUniversalTime().ToString(IsoUtcFormat, CultureInfo.InvariantCulture);

        public static DateTimeOffset ParseUtc(string? raw, DateTimeOffset fallback)
        {
            if (string.IsNullOrWhiteSpace(raw)) return fallback;
            if (DateTimeOffset.TryParse(
                raw,
                CultureInfo.InvariantCulture,
                DateTimeStyles.AssumeUniversal | DateTimeStyles.AdjustToUniversal,
                out var parsed))
            {
                return parsed;
            }
            return fallback;
        }

        public static string SerializeIncidentEvent(IncidentCotEvent evt, bool compactMesh = false)
        {
            if (evt == null) throw new ArgumentNullException(nameof(evt));
            if (evt.Incident == null) throw new ArgumentNullException(nameof(evt.Incident));

            var uid = string.IsNullOrWhiteSpace(evt.Uid)
                ? IncidentCotEvent.BuildUid(evt.Incident.Id)
                : evt.Uid;

            var type = string.IsNullOrWhiteSpace(evt.Type)
                ? IncidentCotEvent.ResolveCotType(evt.Incident.Priority, evt.Incident.State)
                : evt.Type;

            var incEl = new XElement("dispatch_incident",
                new XAttribute("id", evt.Incident.Id),
                new XAttribute("category", evt.Incident.Category),
                new XAttribute("priority", evt.Incident.Priority.ToWire()),
                new XAttribute("state", evt.Incident.State.ToWire()),
                new XAttribute("creator_uid", evt.Incident.CreatorUid));

            if (!string.IsNullOrWhiteSpace(evt.Incident.LinkedUid))
                incEl.Add(new XAttribute("linked_uid", evt.Incident.LinkedUid!));

            var assigned = evt.Incident.AssignedUnits
                .Where(u => !string.IsNullOrWhiteSpace(u))
                .Select(u => u.Trim())
                .Distinct(StringComparer.Ordinal)
                .ToArray();
            if (assigned.Length > 0)
                incEl.Add(new XAttribute("assigned_units", string.Join(",", assigned)));

            incEl.Add(new XAttribute("created_at", FormatUtc(evt.Incident.CreatedAtUtc)));

            if (evt.Incident.UpdatedAtUtc.HasValue)
                incEl.Add(new XAttribute("updated_at", FormatUtc(evt.Incident.UpdatedAtUtc.Value)));

            if (evt.Incident.Notes != null)
                incEl.Add(new XAttribute("notes", evt.Incident.Notes));

            if (!string.IsNullOrWhiteSpace(evt.Incident.VideoUrl))
                incEl.Add(new XAttribute("video_url", evt.Incident.VideoUrl!));

            if (!compactMesh && evt.Incident.Attachments.Count > 0)
            {
                var attachmentsEl = new XElement("attachments");
                foreach (var photo in evt.Incident.Attachments)
                {
                    var photoEl = new XElement("photo",
                        new XAttribute("url", photo.Url ?? string.Empty),
                        new XAttribute("local_hash", photo.LocalHash ?? string.Empty));
                    attachmentsEl.Add(photoEl);
                }
                incEl.Add(attachmentsEl);
            }

            if (!compactMesh && evt.Incident.Logs.Count > 0)
            {
                var logsEl = new XElement("logs");
                foreach (var log in evt.Incident.Logs)
                {
                    logsEl.Add(new XElement("entry",
                        new XAttribute("time", log.Time ?? string.Empty),
                        new XAttribute("unit", log.Unit ?? string.Empty),
                        new XAttribute("text", log.Text ?? string.Empty)));
                }
                incEl.Add(logsEl);
            }

            var detailEl = new XElement("detail");
            if (!string.IsNullOrEmpty(evt.Callsign))
                detailEl.Add(new XElement("contact", new XAttribute("callsign", evt.Callsign)));
            detailEl.Add(incEl);

            if (evt.Medevac != null)
            {
                var m = evt.Medevac;
                var medEl = new XElement("medevac",
                    new XAttribute("title", m.Title ?? string.Empty));
                if (!string.IsNullOrWhiteSpace(m.Freq))
                    medEl.Add(new XAttribute("freq", m.Freq!));
                medEl.Add(
                    new XAttribute("urgent", m.Urgent.ToString(CultureInfo.InvariantCulture)),
                    new XAttribute("priority", m.Priority.ToString(CultureInfo.InvariantCulture)),
                    new XAttribute("routine", m.Routine.ToString(CultureInfo.InvariantCulture)),
                    new XAttribute("equipment_none", m.EquipmentNone ? "true" : "false"),
                    new XAttribute("security", m.Security.ToString(CultureInfo.InvariantCulture)),
                    new XAttribute("hlz_marking", m.HlzMarking.ToString(CultureInfo.InvariantCulture)),
                    new XAttribute("terrain_none", m.TerrainNone ? "true" : "false"));

                foreach (var kvp in m.ExtraAttributes)
                {
                    if (!KnownMedevacAttrs.Contains(kvp.Key))
                        medEl.Add(new XAttribute(kvp.Key, kvp.Value));
                }
                detailEl.Add(medEl);
            }

            var root = BuildEventElement(uid, type, evt.TimeUtc, evt.StartUtc, evt.StaleUtc, evt.How, evt.Point, detailEl);
            return new XDocument(new XDeclaration("1.0", "UTF-8", null), root).ToString(SaveOptions.None);
        }

        private const int MaxXmlChars = 256_000;
        private const int MaxAttachments = 32;
        private const int MaxLogs = 200;
        private const int MaxExtraAttrs = 64;

        private static XDocument? ParseSecureXml(string xml)
        {
            if (string.IsNullOrWhiteSpace(xml) || xml.Length > MaxXmlChars) return null;
            try
            {
                var settings = new XmlReaderSettings
                {
                    DtdProcessing = DtdProcessing.Prohibit,
                    XmlResolver = null,
                    MaxCharactersInDocument = MaxXmlChars
                };
                using var sr = new StringReader(xml);
                using var reader = XmlReader.Create(sr, settings);
                return XDocument.Load(reader);
            }
            catch
            {
                return null;
            }
        }

        public static IncidentCotEvent? ParseIncidentEvent(string xml)
        {
            var doc = ParseSecureXml(xml);
            if (doc == null) return null;

            var root = doc.Root;
            if (root == null || root.Name.LocalName != "event") return null;

            var detail = root.Element("detail");
            var incEl = detail?.Element("dispatch_incident");
            if (incEl == null) return null;

            var id = ((string?)incEl.Attribute("id"))?.Trim();
            if (string.IsNullOrWhiteSpace(id)) return null;

            var expectedUid = IncidentCotEvent.BuildUid(id!);
            var rawUid = ((string?)root.Attribute("uid"))?.Trim();
            if (!string.IsNullOrEmpty(rawUid) && !string.Equals(rawUid, expectedUid, StringComparison.Ordinal))
                return null;

            var now = DateTimeOffset.UtcNow;
            var timeUtc = ParseUtc((string?)root.Attribute("time"), now);
            var startUtc = ParseUtc((string?)root.Attribute("start"), timeUtc);
            var staleUtc = ParseUtc((string?)root.Attribute("stale"), timeUtc.AddHours(6));

            var point = ParsePoint(root.Element("point"));
            var callsign = (string?)detail?.Element("contact")?.Attribute("callsign") ?? string.Empty;

            var assignedRaw = (string?)incEl.Attribute("assigned_units");
            var assignedUnits = string.IsNullOrWhiteSpace(assignedRaw)
                ? new List<string>()
                : assignedRaw!
                    .Split(new[] { ',' }, StringSplitOptions.RemoveEmptyEntries)
                    .Select(u => u.Trim())
                    .Where(u => u.Length > 0)
                    .Distinct(StringComparer.Ordinal)
                    .ToList();

            var updatedRaw = (string?)incEl.Attribute("updated_at");
            DateTimeOffset? updatedAtUtc = string.IsNullOrWhiteSpace(updatedRaw)
                ? (DateTimeOffset?)null
                : ParseUtc(updatedRaw, timeUtc);

            var attachments = new List<IncidentPhoto>();
            var attachmentsEl = incEl.Element("attachments");
            if (attachmentsEl != null)
            {
                foreach (var photoEl in attachmentsEl.Elements("photo").Take(MaxAttachments))
                {
                    attachments.Add(new IncidentPhoto
                    {
                        Url = (string?)photoEl.Attribute("url") ?? string.Empty,
                        LocalHash = (string?)photoEl.Attribute("local_hash") ?? string.Empty
                    });
                }
            }

            var logs = new List<IncidentLogEntry>();
            var logsEl = incEl.Element("logs");
            if (logsEl != null)
            {
                foreach (var entryEl in logsEl.Elements("entry").Take(MaxLogs))
                {
                    logs.Add(new IncidentLogEntry
                    {
                        Time = (string?)entryEl.Attribute("time") ?? string.Empty,
                        Unit = (string?)entryEl.Attribute("unit") ?? string.Empty,
                        Text = (string?)entryEl.Attribute("text") ?? string.Empty
                    });
                }
            }

            MedevacData? medevac = null;
            var medEl = detail?.Element("medevac");
            if (medEl != null)
            {
                medevac = new MedevacData
                {
                    Title = (string?)medEl.Attribute("title") ?? string.Empty,
                    Freq = (string?)medEl.Attribute("freq"),
                    Urgent = ParseInt((string?)medEl.Attribute("urgent"), 1),
                    Priority = ParseInt((string?)medEl.Attribute("priority"), 0),
                    Routine = ParseInt((string?)medEl.Attribute("routine"), 0),
                    EquipmentNone = ParseBool((string?)medEl.Attribute("equipment_none"), true),
                    Security = ParseInt((string?)medEl.Attribute("security"), 0),
                    HlzMarking = ParseInt((string?)medEl.Attribute("hlz_marking"), 3),
                    TerrainNone = ParseBool((string?)medEl.Attribute("terrain_none"), true)
                };
                foreach (var attr in medEl.Attributes())
                {
                    if (medevac.ExtraAttributes.Count >= MaxExtraAttrs) break;
                    if (!KnownMedevacAttrs.Contains(attr.Name.LocalName))
                        medevac.ExtraAttributes[attr.Name.LocalName] = attr.Value;
                }
            }

            return new IncidentCotEvent
            {
                Uid = expectedUid,
                Type = (string?)root.Attribute("type") ?? IncidentCotEvent.TypeNormal,
                TimeUtc = timeUtc,
                StartUtc = startUtc,
                StaleUtc = staleUtc,
                How = (string?)root.Attribute("how") ?? "h-g-i-g-o",
                Point = point,
                Callsign = callsign,
                Incident = new DispatchIncident
                {
                    Id = id!,
                    Category = (string?)incEl.Attribute("category") ?? "OTHER",
                    Priority = WireEnumCodec.ParsePriority((string?)incEl.Attribute("priority")),
                    State = WireEnumCodec.ParseIncidentState((string?)incEl.Attribute("state")),
                    CreatorUid = (string?)incEl.Attribute("creator_uid") ?? string.Empty,
                    LinkedUid = EmptyToNull((string?)incEl.Attribute("linked_uid")),
                    AssignedUnits = assignedUnits,
                    CreatedAtUtc = ParseUtc((string?)incEl.Attribute("created_at"), timeUtc),
                    UpdatedAtUtc = updatedAtUtc,
                    Notes = (string?)incEl.Attribute("notes"),
                    VideoUrl = EmptyToNull((string?)incEl.Attribute("video_url")),
                    Attachments = attachments,
                    Logs = logs
                },
                Medevac = medevac
            };
        }

        public static string SerializeUnitEvent(UnitCotEvent evt)
        {
            if (evt == null) throw new ArgumentNullException(nameof(evt));
            if (evt.DispatchUnit == null) throw new ArgumentNullException(nameof(evt.DispatchUnit));

            var detailEl = new XElement("detail");
            if (!string.IsNullOrWhiteSpace(evt.Callsign))
                detailEl.Add(new XElement("contact", new XAttribute("callsign", evt.Callsign!)));

            detailEl.Add(BuildDispatchUnitElement(evt.DispatchUnit));

            var root = BuildEventElement(
                evt.Uid,
                evt.Type,
                evt.TimeUtc,
                evt.StartUtc,
                evt.StaleUtc,
                evt.How,
                evt.Point,
                detailEl);

            return new XDocument(new XDeclaration("1.0", "UTF-8", null), root).ToString(SaveOptions.None);
        }

        public static string AttachDispatchUnitToEventXml(string existingCotEventXml, DispatchUnit unit)
        {
            if (string.IsNullOrWhiteSpace(existingCotEventXml))
                throw new ArgumentException("Existing CoT event XML cannot be empty.", nameof(existingCotEventXml));
            if (unit == null) throw new ArgumentNullException(nameof(unit));

            var doc = ParseSecureXml(existingCotEventXml)
                ?? throw new ArgumentException("Invalid CoT event XML.", nameof(existingCotEventXml));
            var root = doc.Root ?? throw new InvalidOperationException("Missing root <event> element.");
            var detail = root.Element("detail");
            if (detail == null)
            {
                detail = new XElement("detail");
                root.Add(detail);
            }

            detail.Element("dispatch_unit")?.Remove();
            detail.Add(BuildDispatchUnitElement(unit));
            return doc.ToString(SaveOptions.None);
        }

        public static UnitCotEvent? ParseUnitEvent(string xml)
        {
            var doc = ParseSecureXml(xml);
            if (doc == null) return null;

            var root = doc.Root;
            if (root == null || root.Name.LocalName != "event") return null;

            var detail = root.Element("detail");
            var unitEl = detail?.Element("dispatch_unit");
            if (unitEl == null) return null;

            var now = DateTimeOffset.UtcNow;
            var timeUtc = ParseUtc((string?)root.Attribute("time"), now);

            int? battery = null;
            var batteryRaw = (string?)unitEl.Attribute("battery");
            if (int.TryParse(batteryRaw, NumberStyles.Integer, CultureInfo.InvariantCulture, out var parsedBat))
                battery = parsedBat;

            var groupEl = detail?.Element("__group");
            return new UnitCotEvent
            {
                Uid = (string?)root.Attribute("uid") ?? string.Empty,
                Type = (string?)root.Attribute("type") ?? "a-f-G-U-C",
                TimeUtc = timeUtc,
                StartUtc = ParseUtc((string?)root.Attribute("start"), timeUtc),
                StaleUtc = ParseUtc((string?)root.Attribute("stale"), timeUtc.AddMinutes(5)),
                How = (string?)root.Attribute("how") ?? "m-g",
                Point = ParsePoint(root.Element("point")),
                Callsign = EmptyToNull((string?)detail?.Element("contact")?.Attribute("callsign")),
                TeamName = EmptyToNull((string?)groupEl?.Attribute("name")),
                TeamRole = EmptyToNull((string?)groupEl?.Attribute("role")),
                DispatchUnit = new DispatchUnit
                {
                    Status = WireEnumCodec.ParseUnitStatus((string?)unitEl.Attribute("status")),
                    IncidentId = EmptyToNull((string?)unitEl.Attribute("incident_id")),
                    AlertRadiusMeters = ParseInt((string?)unitEl.Attribute("alert_radius_m"), DispatchUnit.DefaultAlertRadiusMeters),
                    Battery = battery
                }
            };
        }

        private static XElement BuildDispatchUnitElement(DispatchUnit unit)
        {
            var el = new XElement("dispatch_unit",
                new XAttribute("status", unit.Status.ToWire()));

            if (!string.IsNullOrWhiteSpace(unit.IncidentId))
                el.Add(new XAttribute("incident_id", unit.IncidentId!));

            el.Add(new XAttribute("alert_radius_m", unit.AlertRadiusMeters.ToString(CultureInfo.InvariantCulture)));

            if (unit.Battery.HasValue)
                el.Add(new XAttribute("battery", unit.Battery.Value.ToString(CultureInfo.InvariantCulture)));

            return el;
        }

        private static XElement BuildEventElement(
            string uid,
            string type,
            DateTimeOffset timeUtc,
            DateTimeOffset startUtc,
            DateTimeOffset staleUtc,
            string how,
            GeoPoint point,
            XElement detailEl)
        {
            return new XElement("event",
                new XAttribute("version", "2.0"),
                new XAttribute("uid", uid),
                new XAttribute("type", type),
                new XAttribute("time", FormatUtc(timeUtc)),
                new XAttribute("start", FormatUtc(startUtc)),
                new XAttribute("stale", FormatUtc(staleUtc)),
                new XAttribute("how", how),
                new XElement("point",
                    new XAttribute("lat", point.Lat.ToString("G17", CultureInfo.InvariantCulture)),
                    new XAttribute("lon", point.Lon.ToString("G17", CultureInfo.InvariantCulture)),
                    new XAttribute("hae", point.Hae.ToString("G17", CultureInfo.InvariantCulture)),
                    new XAttribute("ce", point.Ce.ToString("G17", CultureInfo.InvariantCulture)),
                    new XAttribute("le", point.Le.ToString("G17", CultureInfo.InvariantCulture))),
                detailEl);
        }

        private static GeoPoint ParsePoint(XElement? pointEl)
        {
            if (pointEl == null) return new GeoPoint();
            return new GeoPoint
            {
                Lat = ParseDouble((string?)pointEl.Attribute("lat"), 0.0),
                Lon = ParseDouble((string?)pointEl.Attribute("lon"), 0.0),
                Hae = ParseDouble((string?)pointEl.Attribute("hae"), 0.0),
                Ce = ParseDouble((string?)pointEl.Attribute("ce"), 10.0),
                Le = ParseDouble((string?)pointEl.Attribute("le"), 10.0)
            };
        }

        private static double ParseDouble(string? raw, double fallback) =>
            double.TryParse(raw, NumberStyles.Float, CultureInfo.InvariantCulture, out var v) ? v : fallback;

        private static int ParseInt(string? raw, int fallback) =>
            int.TryParse(raw, NumberStyles.Integer, CultureInfo.InvariantCulture, out var v) ? v : fallback;

        private static bool ParseBool(string? raw, bool fallback) =>
            bool.TryParse(raw, out var v) ? v : fallback;

        private static string? EmptyToNull(string? raw) =>
            string.IsNullOrWhiteSpace(raw) ? null : raw!.Trim();
    }
}

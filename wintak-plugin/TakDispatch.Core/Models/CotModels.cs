using System;
using System.Collections.Generic;

namespace TakDispatch.Core.Models
{
    public sealed class GeoPoint
    {
        public double Lat { get; set; }
        public double Lon { get; set; }
        public double Hae { get; set; } = 0.0;
        public double Ce { get; set; } = 10.0;
        public double Le { get; set; } = 10.0;
    }

    public sealed class DispatchUnit
    {
        public const int DefaultAlertRadiusMeters = 1500;

        public UnitStatus Status { get; set; } = UnitStatus.Inactive;
        public string? IncidentId { get; set; }
        public int AlertRadiusMeters { get; set; } = DefaultAlertRadiusMeters;
        public int? Battery { get; set; }
    }

    public sealed class UnitCotEvent
    {
        public string Uid { get; set; } = string.Empty;
        public string Type { get; set; } = "a-f-G-U-C";
        public DateTimeOffset TimeUtc { get; set; } = DateTimeOffset.UtcNow;
        public DateTimeOffset StartUtc { get; set; } = DateTimeOffset.UtcNow;
        public DateTimeOffset StaleUtc { get; set; } = DateTimeOffset.UtcNow.AddMinutes(5);
        public string How { get; set; } = "m-g";
        public GeoPoint Point { get; set; } = new GeoPoint();
        public string? Callsign { get; set; }
        public double? SpeedMps { get; set; }
        public string? TeamName { get; set; }
        public string? TeamRole { get; set; }
        public DispatchUnit DispatchUnit { get; set; } = new DispatchUnit();

        public string ResolveSquadKey()
        {
            if (!string.IsNullOrWhiteSpace(Type) && Type.StartsWith("a-f-G-E-V", StringComparison.OrdinalIgnoreCase))
                return "VEHICLES";
            if (!string.IsNullOrWhiteSpace(Callsign))
            {
                var dash = Callsign!.IndexOf('-');
                if (dash > 1)
                    return Callsign.Substring(0, dash).Trim().ToUpperInvariant();
            }
            if (!string.IsNullOrWhiteSpace(TeamName))
                return TeamName!.Trim();
            return "SOLO";
        }
    }

    public sealed class IncidentPhoto
    {
        public string Url { get; set; } = string.Empty;
        public string LocalHash { get; set; } = string.Empty;
    }

    public sealed class IncidentLogEntry
    {
        public string Time { get; set; } = string.Empty;
        public string Unit { get; set; } = string.Empty;
        public string Text { get; set; } = string.Empty;
    }

    public sealed class MedevacData
    {
        public string Title { get; set; } = string.Empty;
        public string? Freq { get; set; }
        public int Urgent { get; set; } = 1;
        public int Priority { get; set; } = 0;
        public int Routine { get; set; } = 0;
        public bool EquipmentNone { get; set; } = true;
        public int Security { get; set; } = 0;
        public int HlzMarking { get; set; } = 3;
        public bool TerrainNone { get; set; } = true;
        public Dictionary<string, string> ExtraAttributes { get; set; } = new Dictionary<string, string>(StringComparer.Ordinal);
    }

    public sealed class DispatchIncident
    {
        public string Id { get; set; } = string.Empty;
        public string Category { get; set; } = "OTHER";
        public IncidentPriority Priority { get; set; } = IncidentPriority.Normal;
        public IncidentState State { get; set; } = IncidentState.Unverified;
        public string CreatorUid { get; set; } = string.Empty;
        public string? LinkedUid { get; set; }
        public List<string> AssignedUnits { get; set; } = new List<string>();
        public DateTimeOffset CreatedAtUtc { get; set; } = DateTimeOffset.UtcNow;
        public DateTimeOffset? UpdatedAtUtc { get; set; }
        public string? Notes { get; set; }
        public string? VideoUrl { get; set; }
        public List<IncidentPhoto> Attachments { get; set; } = new List<IncidentPhoto>();
        public List<IncidentLogEntry> Logs { get; set; } = new List<IncidentLogEntry>();
    }

    public sealed class IncidentCotEvent
    {
        public const string TypeNormal = "b-m-p-s-p-loc";
        public const string TypeEmergency = "b-r-f-h-c";
        public const string UidPrefix = "DISPATCH-";

        public string Uid { get; set; } = string.Empty;
        public string Type { get; set; } = TypeNormal;
        public DateTimeOffset TimeUtc { get; set; } = DateTimeOffset.UtcNow;
        public DateTimeOffset StartUtc { get; set; } = DateTimeOffset.UtcNow;
        public DateTimeOffset StaleUtc { get; set; } = DateTimeOffset.UtcNow.AddHours(6);
        public string How { get; set; } = "h-g-i-g-o";
        public GeoPoint Point { get; set; } = new GeoPoint();
        public string Callsign { get; set; } = string.Empty;
        public DispatchIncident Incident { get; set; } = new DispatchIncident();
        public MedevacData? Medevac { get; set; }

        public DateTimeOffset EffectiveUpdatedAtUtc => Incident.UpdatedAtUtc ?? TimeUtc;

        public static string BuildUid(string incidentId) => UidPrefix + incidentId;

        public static string ResolveCotType(IncidentPriority priority, IncidentState state)
        {
            if (state == IncidentState.Closed) return TypeNormal;
            return priority == IncidentPriority.Emergency ? TypeEmergency : TypeNormal;
        }

        public static DateTimeOffset ComputeStaleUtc(DateTimeOffset timeUtc, IncidentState state)
        {
            return state == IncidentState.Closed
                ? timeUtc.AddMinutes(5)
                : timeUtc.AddHours(6);
        }
    }
}

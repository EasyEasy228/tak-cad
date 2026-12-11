using System;

namespace TakDispatch.Core.Models
{
    public enum UnitStatus
    {
        Inactive,
        Patrol,
        Assigned
    }

    public enum IncidentPriority
    {
        Normal,
        Urgent,
        Emergency
    }

    public enum IncidentState
    {
        Unverified,
        Pending,
        EnRoute,
        OnScene,
        Closed
    }

    public static class WireEnumCodec
    {
        public static string ToWire(this UnitStatus value) => value switch
        {
            UnitStatus.Inactive => "INACTIVE",
            UnitStatus.Patrol => "PATROL",
            UnitStatus.Assigned => "ASSIGNED",
            _ => "INACTIVE"
        };

        public static UnitStatus ParseUnitStatus(string? raw, UnitStatus fallback = UnitStatus.Inactive)
        {
            if (string.IsNullOrWhiteSpace(raw)) return fallback;
            return raw!.Trim().ToUpperInvariant() switch
            {
                "INACTIVE" => UnitStatus.Inactive,
                "PATROL" => UnitStatus.Patrol,
                "ASSIGNED" => UnitStatus.Assigned,
                _ => fallback
            };
        }

        public static string ToWire(this IncidentPriority value) => value switch
        {
            IncidentPriority.Normal => "NORMAL",
            IncidentPriority.Urgent => "URGENT",
            IncidentPriority.Emergency => "EMERGENCY",
            _ => "NORMAL"
        };

        public static IncidentPriority ParsePriority(string? raw, IncidentPriority fallback = IncidentPriority.Normal)
        {
            if (string.IsNullOrWhiteSpace(raw)) return fallback;
            return raw!.Trim().ToUpperInvariant() switch
            {
                "NORMAL" => IncidentPriority.Normal,
                "URGENT" => IncidentPriority.Urgent,
                "EMERGENCY" => IncidentPriority.Emergency,
                _ => fallback
            };
        }

        public static string ToWire(this IncidentState value) => value switch
        {
            IncidentState.Unverified => "UNVERIFIED",
            IncidentState.Pending => "PENDING",
            IncidentState.EnRoute => "EN_ROUTE",
            IncidentState.OnScene => "ON_SCENE",
            IncidentState.Closed => "CLOSED",
            _ => "PENDING"
        };

        public static IncidentState ParseIncidentState(string? raw, IncidentState fallback = IncidentState.Pending)
        {
            if (string.IsNullOrWhiteSpace(raw)) return fallback;
            return raw!.Trim().ToUpperInvariant() switch
            {
                "UNVERIFIED" => IncidentState.Unverified,
                "PENDING" => IncidentState.Pending,
                "EN_ROUTE" => IncidentState.EnRoute,
                "ON_SCENE" => IncidentState.OnScene,
                "CLOSED" => IncidentState.Closed,
                _ => fallback
            };
        }
    }
}

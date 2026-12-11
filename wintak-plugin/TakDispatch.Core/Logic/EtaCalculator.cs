using System;

namespace TakDispatch.Core.Logic
{
    public static class EtaCalculator
    {
        public const double DefaultPatrolSpeedMps = 11.11; // ~40 km/h
        public const double MinValidSpeedMps = 1.0;        // ~3.6 km/h

        public static TimeSpan EstimateEta(double distanceMeters, double? currentSpeedMps = null)
        {
            if (distanceMeters <= 0) return TimeSpan.Zero;
            var speed = currentSpeedMps.HasValue && currentSpeedMps.Value >= MinValidSpeedMps
                ? currentSpeedMps.Value
                : DefaultPatrolSpeedMps;
            return TimeSpan.FromSeconds(distanceMeters / speed);
        }

        public static string FormatEta(TimeSpan eta, bool russian = true)
        {
            if (eta.TotalSeconds < 60) return russian ? "<1 мин" : "<1 min";
            if (eta.TotalHours >= 1)
                return russian
                    ? $"~{(int)eta.TotalHours}ч {eta.Minutes}м"
                    : $"~{(int)eta.TotalHours}h {eta.Minutes}m";
            return russian ? $"~{(int)Math.Ceiling(eta.TotalMinutes)} мин" : $"~{(int)Math.Ceiling(eta.TotalMinutes)} min";
        }
    }
}

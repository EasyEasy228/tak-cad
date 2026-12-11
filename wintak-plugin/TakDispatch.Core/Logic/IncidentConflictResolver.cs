using System;
using System.Collections.Generic;
using System.Linq;
using TakDispatch.Core.Models;
using TakDispatch.Core.Xml;

namespace TakDispatch.Core.Logic
{
    public static class IncidentConflictResolver
    {
        public static IncidentCotEvent Resolve(IncidentCotEvent local, IncidentCotEvent remote)
        {
            if (local == null) throw new ArgumentNullException(nameof(local));
            if (remote == null) throw new ArgumentNullException(nameof(remote));
            if (!string.Equals(local.Incident.Id, remote.Incident.Id, StringComparison.Ordinal))
                throw new ArgumentException("Cannot resolve conflict for different incident IDs.");

            var localTs = local.EffectiveUpdatedAtUtc;
            var remoteTs = remote.EffectiveUpdatedAtUtc;
            var skew = (localTs - remoteTs).Duration();

            IncidentCotEvent winner;
            IncidentCotEvent loser;

            // Explicit Unassign / crew release: newer timestamp + more logs + fewer assigned units (or return to PENDING with 0 units)
            var isExplicitUnassign =
                remoteTs > localTs &&
                remote.Incident.Logs.Count > local.Incident.Logs.Count &&
                remote.Incident.AssignedUnits.Count < local.Incident.AssignedUnits.Count;

            if (isExplicitUnassign)
            {
                winner = remote;
                loser = local;
            }
            // Within 60s clock-skew window between devices (PC vs EUD), prefer forward lifecycle progression
            // (UNVERIFIED < PENDING < EN_ROUTE < ON_SCENE < CLOSED) or more log entries.
            else if (skew <= TimeSpan.FromSeconds(60) && remote.Incident.State != local.Incident.State)
            {
                if ((int)remote.Incident.State > (int)local.Incident.State)
                {
                    winner = remote;
                    loser = local;
                }
                else
                {
                    winner = local;
                    loser = remote;
                }
            }
            else if (skew <= TimeSpan.FromSeconds(60) && remote.Incident.Logs.Count != local.Incident.Logs.Count)
            {
                if (remote.Incident.Logs.Count > local.Incident.Logs.Count)
                {
                    winner = remote;
                    loser = local;
                }
                else
                {
                    winner = local;
                    loser = remote;
                }
            }
            else
            {
                winner = remoteTs > localTs ? remote : local;
                loser = ReferenceEquals(winner, remote) ? local : remote;
            }

            // Terminal CLOSED guard: if timestamps are equal and one is CLOSED, CLOSED wins.
            if (remoteTs == localTs && remote.Incident.State == IncidentState.Closed && local.Incident.State != IncidentState.Closed)
            {
                winner = remote;
                loser = local;
            }

            List<string> mergedUnits;
            if (winner.Incident.State == IncidentState.Closed || isExplicitUnassign ||
                (winner.Incident.State == IncidentState.Pending && winner.Incident.AssignedUnits.Count == 0))
            {
                mergedUnits = new List<string>(winner.Incident.AssignedUnits);
            }
            else
            {
                mergedUnits = winner.Incident.AssignedUnits
                    .Concat(loser.Incident.AssignedUnits)
                    .Where(u => !string.IsNullOrWhiteSpace(u))
                    .Distinct(StringComparer.Ordinal)
                    .ToList();
            }

            var mergedAttachments = MergeAttachments(winner.Incident.Attachments, loser.Incident.Attachments);
            var mergedLogs = MergeLogs(winner.Incident.Logs, loser.Incident.Logs);

            return new IncidentCotEvent
            {
                Uid = winner.Uid,
                Type = winner.Type,
                TimeUtc = winner.TimeUtc,
                StartUtc = winner.StartUtc,
                StaleUtc = winner.StaleUtc,
                How = winner.How,
                Point = new GeoPoint
                {
                    Lat = winner.Point.Lat,
                    Lon = winner.Point.Lon,
                    Hae = winner.Point.Hae,
                    Ce = winner.Point.Ce,
                    Le = winner.Point.Le
                },
                Callsign = winner.Callsign,
                Medevac = winner.Medevac ?? loser.Medevac,
                Incident = new DispatchIncident
                {
                    Id = winner.Incident.Id,
                    Category = winner.Incident.Category,
                    Priority = winner.Incident.Priority,
                    State = winner.Incident.State,
                    CreatorUid = winner.Incident.CreatorUid,
                    LinkedUid = winner.Incident.LinkedUid,
                    AssignedUnits = mergedUnits,
                    CreatedAtUtc = winner.Incident.CreatedAtUtc <= loser.Incident.CreatedAtUtc
                        ? winner.Incident.CreatedAtUtc
                        : loser.Incident.CreatedAtUtc,
                    UpdatedAtUtc = winner.EffectiveUpdatedAtUtc,
                    Notes = winner.Incident.Notes,
                    Attachments = mergedAttachments,
                    Logs = mergedLogs
                }
            };
        }

        public static (IncidentCotEvent Primary, IncidentCotEvent ClosedDuplicate) MergeDuplicate(
            IncidentCotEvent primary,
            IncidentCotEvent duplicate,
            DateTimeOffset mergeTimeUtc,
            string dispatcherCallsign)
        {
            if (primary == null) throw new ArgumentNullException(nameof(primary));
            if (duplicate == null) throw new ArgumentNullException(nameof(duplicate));

            var mergedUnits = primary.Incident.AssignedUnits
                .Concat(duplicate.Incident.AssignedUnits)
                .Where(u => !string.IsNullOrWhiteSpace(u))
                .Distinct(StringComparer.Ordinal)
                .ToList();

            var mergedAttachments = MergeAttachments(primary.Incident.Attachments, duplicate.Incident.Attachments);
            var mergedLogs = MergeLogs(primary.Incident.Logs, duplicate.Incident.Logs);
            mergedLogs.Add(new IncidentLogEntry
            {
                Time = CotXmlSerializer.FormatUtc(mergeTimeUtc),
                Unit = dispatcherCallsign,
                Text = $"Объединён с дублем {duplicate.Incident.Id}"
            });

            var higherPriority = (IncidentPriority)Math.Max((int)primary.Incident.Priority, (int)duplicate.Incident.Priority);

            var updatedPrimary = new IncidentCotEvent
            {
                Uid = primary.Uid,
                Type = IncidentCotEvent.ResolveCotType(higherPriority, primary.Incident.State),
                TimeUtc = mergeTimeUtc,
                StartUtc = mergeTimeUtc,
                StaleUtc = IncidentCotEvent.ComputeStaleUtc(mergeTimeUtc, primary.Incident.State),
                How = primary.How,
                Point = primary.Point,
                Callsign = primary.Callsign,
                Medevac = primary.Medevac ?? duplicate.Medevac,
                Incident = new DispatchIncident
                {
                    Id = primary.Incident.Id,
                    Category = primary.Incident.Category,
                    Priority = higherPriority,
                    State = primary.Incident.State,
                    CreatorUid = primary.Incident.CreatorUid,
                    LinkedUid = primary.Incident.LinkedUid ?? duplicate.Incident.LinkedUid,
                    AssignedUnits = mergedUnits,
                    CreatedAtUtc = primary.Incident.CreatedAtUtc,
                    UpdatedAtUtc = mergeTimeUtc,
                    Notes = primary.Incident.Notes,
                    Attachments = mergedAttachments,
                    Logs = mergedLogs
                }
            };

            var dupLogs = new List<IncidentLogEntry>(duplicate.Incident.Logs)
            {
                new IncidentLogEntry
                {
                    Time = CotXmlSerializer.FormatUtc(mergeTimeUtc),
                    Unit = dispatcherCallsign,
                    Text = $"Закрыт как дубль {primary.Incident.Id}"
                }
            };

            var closedDuplicate = new IncidentCotEvent
            {
                Uid = duplicate.Uid,
                Type = IncidentCotEvent.TypeNormal,
                TimeUtc = mergeTimeUtc,
                StartUtc = mergeTimeUtc,
                StaleUtc = IncidentCotEvent.ComputeStaleUtc(mergeTimeUtc, IncidentState.Closed),
                How = duplicate.How,
                Point = duplicate.Point,
                Callsign = duplicate.Callsign,
                Incident = new DispatchIncident
                {
                    Id = duplicate.Incident.Id,
                    Category = duplicate.Incident.Category,
                    Priority = duplicate.Incident.Priority,
                    State = IncidentState.Closed,
                    CreatorUid = duplicate.Incident.CreatorUid,
                    LinkedUid = duplicate.Incident.LinkedUid,
                    AssignedUnits = new List<string>(),
                    CreatedAtUtc = duplicate.Incident.CreatedAtUtc,
                    UpdatedAtUtc = mergeTimeUtc,
                    Notes = $"Дубль {primary.Incident.Id}",
                    Attachments = new List<IncidentPhoto>(duplicate.Incident.Attachments),
                    Logs = dupLogs
                }
            };

            return (updatedPrimary, closedDuplicate);
        }

        public static IncidentCotEvent CreateSosIncident(
            string incidentId,
            string creatorUid,
            string callerCallsign,
            GeoPoint point,
            DateTimeOffset nowUtc,
            string? freq = null,
            string? notes = null)
        {
            return new IncidentCotEvent
            {
                Uid = IncidentCotEvent.BuildUid(incidentId),
                Type = IncidentCotEvent.TypeEmergency,
                TimeUtc = nowUtc,
                StartUtc = nowUtc,
                StaleUtc = IncidentCotEvent.ComputeStaleUtc(nowUtc, IncidentState.Pending),
                How = "h-g-i-g-o",
                Point = point,
                Callsign = $"{incidentId}: SOS {callerCallsign}",
                Incident = new DispatchIncident
                {
                    Id = incidentId,
                    Category = "MEDEVAC",
                    Priority = IncidentPriority.Emergency,
                    State = IncidentState.Pending, // SOS skips UNVERIFIED
                    CreatorUid = creatorUid,
                    LinkedUid = creatorUid,
                    CreatedAtUtc = nowUtc,
                    UpdatedAtUtc = nowUtc,
                    Notes = notes ?? $"SOS от {callerCallsign}",
                    Logs = new List<IncidentLogEntry>
                    {
                        new IncidentLogEntry
                        {
                            Time = CotXmlSerializer.FormatUtc(nowUtc),
                            Unit = callerCallsign,
                            Text = "Активирован SOS"
                        }
                    }
                },
                Medevac = new MedevacData
                {
                    Title = $"SOS {callerCallsign}",
                    Freq = freq,
                    Urgent = 1
                }
            };
        }

        private static List<IncidentPhoto> MergeAttachments(List<IncidentPhoto> first, List<IncidentPhoto> second)
        {
            var seen = new HashSet<string>(StringComparer.Ordinal);
            var result = new List<IncidentPhoto>();
            foreach (var p in first.Concat(second))
            {
                var key = !string.IsNullOrWhiteSpace(p.LocalHash) ? p.LocalHash : p.Url;
                if (seen.Add(key))
                    result.Add(new IncidentPhoto { Url = p.Url, LocalHash = p.LocalHash });
            }
            return result;
        }

        private static List<IncidentLogEntry> MergeLogs(List<IncidentLogEntry> first, List<IncidentLogEntry> second)
        {
            var seen = new HashSet<string>(StringComparer.Ordinal);
            var result = new List<IncidentLogEntry>();
            foreach (var entry in first.Concat(second))
            {
                var key = $"{entry.Time}|{entry.Unit}|{entry.Text}";
                if (seen.Add(key))
                    result.Add(new IncidentLogEntry { Time = entry.Time, Unit = entry.Unit, Text = entry.Text });
            }
            return result;
        }
    }
}

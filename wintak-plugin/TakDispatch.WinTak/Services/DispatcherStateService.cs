using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.ComponentModel;
using System.IO;
using System.Linq;
using System.Media;
using System.Runtime.CompilerServices;
using System.Text;
using System.Windows;
using System.Xml.Linq;
using TakDispatch.Core.Logic;
using TakDispatch.Core.Models;
using TakDispatch.Core.Xml;

namespace TakDispatch.WinTak.Services
{
    public sealed class IncidentCardVm : INotifyPropertyChanged
    {
        private IncidentCotEvent _model;
        private bool _isSelected;
        private bool _isNoAckAlert;
        private bool _isEscalationAlert;
        private string _elapsedText = "00:00";
        private string? _nearbyUasVideoUrl;

        private readonly Func<string, string>? _callsignResolver;
        private readonly Func<IEnumerable<string>, string>? _assignedSummaryResolver;

        public IncidentCardVm(
            IncidentCotEvent model,
            Func<string, string>? callsignResolver = null,
            Func<IEnumerable<string>, string>? assignedSummaryResolver = null)
        {
            _model = model;
            _callsignResolver = callsignResolver;
            _assignedSummaryResolver = assignedSummaryResolver;
            RefreshTimer(DateTimeOffset.UtcNow);
        }

        public IncidentCotEvent Model
        {
            get => _model;
            set
            {
                _model = value;
                OnPropertyChanged(string.Empty);
            }
        }

        public string Id => _model.Incident.Id;
        public string Category => _model.Incident.Category;
        public string Callsign => string.IsNullOrWhiteSpace(_model.Callsign) ? _model.Incident.Id : _model.Callsign;
        public IncidentPriority Priority => _model.Incident.Priority;
        public IncidentState State => _model.Incident.State;
        public string Notes => _model.Incident.Notes ?? (LocalizationService.Instance.IsRussian ? "Без описания" : "No description");
        public bool HasAssignedUnits => _model.Incident.AssignedUnits.Count > 0;
        public bool IsUnassignedApproved => _model.Incident.State == IncidentState.Pending && _model.Incident.AssignedUnits.Count == 0;
        public string AssignedSummary => _model.Incident.AssignedUnits.Count == 0
            ? (LocalizationService.Instance.IsRussian ? "Не назначено" : "Unassigned")
            : (_assignedSummaryResolver != null
                ? _assignedSummaryResolver(_model.Incident.AssignedUnits)
                : string.Join(", ", _model.Incident.AssignedUnits.Select(u => _callsignResolver != null ? _callsignResolver(u) : u)));

        public string LatestReportText
        {
            get
            {
                if (_model.Incident.Logs.Count == 0) return string.Empty;
                var last = _model.Incident.Logs[_model.Incident.Logs.Count - 1];
                return $"{last.Unit}: {last.Text}";
            }
        }

        public bool HasLatestReport => _model.Incident.Logs.Count > 0;

        public string LatestReportColorHex
        {
            get
            {
                var txt = LatestReportText.ToUpperInvariant();
                if (txt.Contains("КОНТАКТ") || txt.Contains("SOS")) return "#FF5252";
                if (txt.Contains("ПОМОЩЬ")) return "#F5A52D";
                if (txt.Contains("ЧИСТО")) return "#41DC78";
                return "#93C5FD";
            }
        }

        public List<string> FormattedLogs => _model.Incident.Logs
            .Select(l => $"[{FormatShortTime(l.Time)}] {l.Unit}: {l.Text}")
            .Reverse()
            .Take(8)
            .ToList();

        private static string FormatShortTime(string raw)
        {
            if (string.IsNullOrWhiteSpace(raw)) return "--:--";
            if (raw.Length >= 19 && raw[10] == 'T') return raw.Substring(11, 8);
            return raw;
        }

        public bool IsUnverified => _model.Incident.State == IncidentState.Unverified;
        public bool IsActive => _model.Incident.State != IncidentState.Closed;

        public bool IsNoAckAlert
        {
            get => _isNoAckAlert;
            set
            {
                if (_isNoAckAlert == value) return;
                _isNoAckAlert = value;
                OnPropertyChanged();
            }
        }

        public bool IsEscalationAlert
        {
            get => _isEscalationAlert;
            set
            {
                if (_isEscalationAlert == value) return;
                _isEscalationAlert = value;
                OnPropertyChanged();
            }
        }

        public string? VideoUrl => !string.IsNullOrWhiteSpace(_model.Incident.VideoUrl) ? _model.Incident.VideoUrl : _nearbyUasVideoUrl;
        public bool HasVideo => !string.IsNullOrWhiteSpace(VideoUrl);

        public void SetNearbyUasVideo(string? url)
        {
            if (string.Equals(_nearbyUasVideoUrl, url, StringComparison.Ordinal)) return;
            _nearbyUasVideoUrl = url;
            OnPropertyChanged(nameof(VideoUrl));
            OnPropertyChanged(nameof(HasVideo));
        }

        public string StateLabel => _model.Incident.State switch
        {
            IncidentState.Unverified => LocalizationService.Instance.IsRussian ? "НА ПРОВЕРКЕ" : "UNVERIFIED",
            IncidentState.Pending => LocalizationService.Instance.IsRussian ? "ОЖИДАЕТ" : "PENDING",
            IncidentState.EnRoute => LocalizationService.Instance.IsRussian ? "В ПУТИ" : "EN ROUTE",
            IncidentState.OnScene => LocalizationService.Instance.IsRussian ? "НА МЕСТЕ" : "ON SCENE",
            IncidentState.Closed => LocalizationService.Instance.IsRussian ? "ЗАКРЫТ" : "CLOSED",
            _ => _model.Incident.State.ToWire()
        };

        public string AccentHex => _model.Incident.Priority switch
        {
            IncidentPriority.Emergency => "#F53232",
            IncidentPriority.Urgent => "#F5A52D",
            _ => _model.Incident.State == IncidentState.Unverified ? "#A855F7" : "#3B82F6"
        };

        public bool IsSelected
        {
            get => _isSelected;
            set
            {
                if (_isSelected == value) return;
                _isSelected = value;
                OnPropertyChanged();
            }
        }

        public string ElapsedText
        {
            get => _elapsedText;
            private set
            {
                if (_elapsedText == value) return;
                _elapsedText = value;
                OnPropertyChanged();
            }
        }

        public void RefreshTimer(DateTimeOffset nowUtc)
        {
            var span = nowUtc - _model.Incident.CreatedAtUtc;
            if (span < TimeSpan.Zero) span = TimeSpan.Zero;
            ElapsedText = span.TotalHours >= 1
                ? $"{(int)span.TotalHours:D2}:{span.Minutes:D2}:{span.Seconds:D2}"
                : $"{span.Minutes:D2}:{span.Seconds:D2}";
        }

        public event PropertyChangedEventHandler? PropertyChanged;
        private void OnPropertyChanged([CallerMemberName] string? name = null) =>
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
    }

    public sealed class UnitRowVm : INotifyPropertyChanged
    {
        private UnitCotEvent _model;
        private string _distanceText = "—";
        private string _etaText = "—";
        private string _lastPingText = "0с";

        public UnitRowVm(UnitCotEvent model)
        {
            _model = model;
            RefreshPing(DateTimeOffset.UtcNow);
        }

        public UnitCotEvent Model
        {
            get => _model;
            set
            {
                _model = value;
                OnPropertyChanged(string.Empty);
            }
        }

        public string Uid => _model.Uid;
        public string Callsign => string.IsNullOrWhiteSpace(_model.Callsign) ? _model.Uid : _model.Callsign!;
        public string SquadName => _model.ResolveSquadKey();
        public bool IsAssignedToIncident => _model.DispatchUnit.Status == UnitStatus.Assigned && !string.IsNullOrWhiteSpace(_model.DispatchUnit.IncidentId);
        public UnitStatus Status => _model.DispatchUnit.Status;
        public string StatusLabel => _model.DispatchUnit.Status switch
        {
            UnitStatus.Inactive => LocalizationService.Instance.IsRussian ? "НЕАКТИВЕН" : "INACTIVE",
            UnitStatus.Patrol => LocalizationService.Instance.IsRussian ? "ПАТРУЛЬ" : "PATROL",
            UnitStatus.Assigned => LocalizationService.Instance.IsRussian ? "НАЗНАЧЕН" : "ASSIGNED",
            _ => "INACTIVE"
        };
        public string StatusDotHex => _model.DispatchUnit.Status switch
        {
            UnitStatus.Patrol => "#41DC78",
            UnitStatus.Assigned => "#F5A52D",
            _ => "#6E7681"
        };
        public string ActiveIncident => _model.DispatchUnit.IncidentId ?? "—";
        public string BatteryText => _model.DispatchUnit.Battery.HasValue ? $"{_model.DispatchUnit.Battery.Value}%" : "—";

        public string DistanceText
        {
            get => _distanceText;
            set
            {
                if (_distanceText == value) return;
                _distanceText = value;
                OnPropertyChanged();
            }
        }

        public string EtaText
        {
            get => _etaText;
            set
            {
                if (_etaText == value) return;
                _etaText = value;
                OnPropertyChanged();
            }
        }

        public string LastPingText
        {
            get => _lastPingText;
            private set
            {
                if (_lastPingText == value) return;
                _lastPingText = value;
                OnPropertyChanged();
            }
        }

        public void RefreshPing(DateTimeOffset nowUtc)
        {
            var age = nowUtc - _model.TimeUtc;
            if (age < TimeSpan.Zero) age = TimeSpan.Zero;
            LastPingText = age.TotalMinutes >= 1
                ? $"{(int)age.TotalMinutes}м {age.Seconds}с"
                : $"{(int)age.TotalSeconds}с";
        }

        public event PropertyChangedEventHandler? PropertyChanged;
        private void OnPropertyChanged([CallerMemberName] string? name = null) =>
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
    }

    public sealed class SquadDispatchOption
    {
        public string SquadName { get; set; } = string.Empty;
        public List<string> UnitUids { get; set; } = new List<string>();
        public int AvailableCount { get; set; }
        public int TotalCount { get; set; }
        public double MinDistanceMeters { get; set; }
        public string EtaText { get; set; } = "—";
        public int? MinBattery { get; set; }
        public bool HasLowBattery => MinBattery.HasValue && MinBattery.Value < 20;
    }

    public sealed class SquadBarItem
    {
        public string SquadName { get; set; } = string.Empty;
        public string SummaryText { get; set; } = string.Empty;
        public string DotColorHex { get; set; } = "#41DC78";
        public double LeadLat { get; set; }
        public double LeadLon { get; set; }
    }

    public sealed class ReportFeedItem
    {
        public string Time { get; set; } = string.Empty;
        public string IncidentId { get; set; } = string.Empty;
        public string Unit { get; set; } = string.Empty;
        public string Text { get; set; } = string.Empty;
        public string AccentHex { get; set; } = "#93C5FD";
    }

    public sealed class DispatcherStateService : INotifyPropertyChanged
    {
        private readonly object _sync = new object();
        private readonly Dictionary<string, IncidentCardVm> _incidentMap = new Dictionary<string, IncidentCardVm>(StringComparer.Ordinal);
        private readonly Dictionary<string, UnitRowVm> _unitMap = new Dictionary<string, UnitRowVm>(StringComparer.Ordinal);
        private readonly HashSet<string> _seenFeedKeys = new HashSet<string>(StringComparer.Ordinal);
        private readonly Dictionary<string, DateTimeOffset> _pendingAckSince = new Dictionary<string, DateTimeOffset>(StringComparer.Ordinal);
        private readonly HashSet<string> _noAckSoundPlayed = new HashSet<string>(StringComparer.Ordinal);
        private readonly Dictionary<string, (GeoPoint Point, string VideoUrl)> _uasStreams = new Dictionary<string, (GeoPoint, string)>(StringComparer.Ordinal);
        private readonly string _persistPath;
        private int _counter = (int)(DateTimeOffset.UtcNow.ToUnixTimeSeconds() % 900) + 100;
        private IncidentCardVm? _selectedIncident;
        private string _activeFilter = "ALL"; // ALL, UNVERIFIED, EMERGENCY, ACTIVE, ARCHIVE
        private bool _isLoadingFromDisk;
        private bool _compactMeshMode;

        public bool CompactMeshMode
        {
            get => _compactMeshMode;
            set
            {
                if (_compactMeshMode == value) return;
                _compactMeshMode = value;
                OnPropertyChanged();
            }
        }

        public DispatcherStateService()
        {
            var dir = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),
                "WinTAK",
                "TakCad");
            Directory.CreateDirectory(dir);
            _persistPath = Path.Combine(dir, "incidents_store.xml");
            LocalizationService.Instance.LanguageChanged += () => RunOnUi(() =>
            {
                foreach (var i in VisibleIncidents) i.Model = i.Model;
                foreach (var u in Units) u.Model = u.Model;
            });
            LoadPersistedIncidents();
        }

        public void UpsertUasVideoFeed(string uid, double lat, double lon, string videoUrl)
        {
            if (string.IsNullOrWhiteSpace(uid) || string.IsNullOrWhiteSpace(videoUrl)) return;
            lock (_sync)
            {
                _uasStreams[uid] = (new GeoPoint { Lat = lat, Lon = lon }, videoUrl);
            }
            RunOnUi(MatchUasStreamsToIncidents);
        }

        private void MatchUasStreamsToIncidents()
        {
            List<KeyValuePair<string, (GeoPoint Point, string VideoUrl)>> streams;
            List<IncidentCardVm> incs;
            lock (_sync)
            {
                streams = _uasStreams.ToList();
                incs = _incidentMap.Values.ToList();
            }
            if (streams.Count == 0) return;

            foreach (var inc in incs)
            {
                string? bestUrl = null;
                double bestDist = 5000.0; // within 5 km of incident
                foreach (var s in streams)
                {
                    var d = HaversineMeters(inc.Model.Point.Lat, inc.Model.Point.Lon, s.Value.Point.Lat, s.Value.Point.Lon);
                    if (d < bestDist)
                    {
                        bestDist = d;
                        bestUrl = s.Value.VideoUrl;
                    }
                }
                inc.SetNearbyUasVideo(bestUrl);
            }
        }

        public List<SquadDispatchOption> GetSortedSquadsForIncident(string incidentId)
        {
            GeoPoint? incPt = null;
            lock (_sync)
            {
                if (_incidentMap.TryGetValue(incidentId, out var vm))
                    incPt = vm.Model.Point;
            }

            var ru = LocalizationService.Instance.IsRussian;
            var groups = Units
                .Where(u => u.SquadName != "VEHICLES")
                .GroupBy(u => u.SquadName, StringComparer.OrdinalIgnoreCase);

            var result = new List<SquadDispatchOption>();
            foreach (var g in groups)
            {
                var all = g.ToList();
                var active = all.Where(u => u.Status == UnitStatus.Patrol || u.Status == UnitStatus.Assigned).ToList();
                var free = all.Where(u => u.Status == UnitStatus.Patrol).ToList();
                var targetUnits = free.Count > 0 ? free : active;
                if (targetUnits.Count == 0) continue; // Skip fully INACTIVE / LEAVE squads

                double minD = double.MaxValue;
                double? bestSpeed = null;
                int? minBat = null;
                foreach (var u in targetUnits)
                {
                    if (incPt != null)
                    {
                        var d = HaversineMeters(u.Model.Point.Lat, u.Model.Point.Lon, incPt.Lat, incPt.Lon);
                        if (d < minD)
                        {
                            minD = d;
                            bestSpeed = u.Model.SpeedMps;
                        }
                    }
                    if (u.Model.DispatchUnit.Battery.HasValue)
                    {
                        if (!minBat.HasValue || u.Model.DispatchUnit.Battery.Value < minBat.Value)
                            minBat = u.Model.DispatchUnit.Battery.Value;
                    }
                }

                result.Add(new SquadDispatchOption
                {
                    SquadName = g.Key,
                    UnitUids = targetUnits.Select(u => u.Uid).ToList(),
                    AvailableCount = free.Count,
                    TotalCount = all.Count,
                    MinDistanceMeters = minD,
                    EtaText = minD < double.MaxValue ? EtaCalculator.FormatEta(EtaCalculator.EstimateEta(minD, bestSpeed), ru) : "—",
                    MinBattery = minBat
                });
            }

            return result
                .OrderBy(s => s.AvailableCount > 0 ? 0 : 1)
                .ThenBy(s => s.MinDistanceMeters)
                .ToList();
        }

        public string FormatAssignedSummary(IEnumerable<string> uids)
        {
            var list = uids.Where(u => !string.IsNullOrWhiteSpace(u)).Distinct(StringComparer.Ordinal).ToList();
            if (list.Count == 0)
                return LocalizationService.Instance.IsRussian ? "Не назначено" : "Unassigned";

            var grouped = new Dictionary<string, List<string>>(StringComparer.OrdinalIgnoreCase);
            var singles = new List<string>();
            lock (_sync)
            {
                foreach (var uid in list)
                {
                    if (_unitMap.TryGetValue(uid, out var row))
                    {
                        var sq = row.SquadName;
                        if (sq != "SOLO" && sq != "VEHICLES")
                        {
                            if (!grouped.TryGetValue(sq, out var members))
                            {
                                members = new List<string>();
                                grouped[sq] = members;
                            }
                            members.Add(row.Callsign);
                            continue;
                        }
                        singles.Add(row.Callsign);
                    }
                    else
                    {
                        singles.Add(uid);
                    }
                }
            }

            var parts = new List<string>();
            foreach (var kv in grouped)
            {
                parts.Add(kv.Value.Count >= 2 ? $"{kv.Key} ({kv.Value.Count})" : kv.Value[0]);
            }
            parts.AddRange(singles);
            return string.Join(", ", parts);
        }

        public List<(UnitRowVm Unit, double DistanceMeters, string EtaText)> GetSortedPatrolUnitsForIncident(string incidentId)
        {
            GeoPoint? incPt = null;
            lock (_sync)
            {
                if (_incidentMap.TryGetValue(incidentId, out var vm))
                    incPt = vm.Model.Point;
            }

            var ru = LocalizationService.Instance.IsRussian;
            return Units
                .Select(u =>
                {
                    var d = incPt != null ? HaversineMeters(u.Model.Point.Lat, u.Model.Point.Lon, incPt.Lat, incPt.Lon) : double.MaxValue;
                    var eta = d < double.MaxValue ? EtaCalculator.FormatEta(EtaCalculator.EstimateEta(d, u.Model.SpeedMps), ru) : "—";
                    return (u, d, eta);
                })
                .OrderBy(x => x.u.Status == UnitStatus.Patrol ? 0 : 1)
                .ThenBy(x => x.d)
                .ToList();
        }

        public string ResolveCallsign(string uid)
        {
            lock (_sync)
            {
                if (_unitMap.TryGetValue(uid, out var u) && !string.IsNullOrWhiteSpace(u.Callsign))
                    return u.Callsign;
            }
            return uid;
        }

        public GeoPoint? GetUnitPoint(string uid)
        {
            lock (_sync)
            {
                if (_unitMap.TryGetValue(uid, out var u))
                    return u.Model.Point;
            }
            return null;
        }

        public ObservableCollection<IncidentCardVm> VisibleIncidents { get; } = new ObservableCollection<IncidentCardVm>();
        public ObservableCollection<IncidentCardVm> ActiveIncidents { get; } = new ObservableCollection<IncidentCardVm>();
        public ObservableCollection<IncidentCardVm> ArchivedIncidents { get; } = new ObservableCollection<IncidentCardVm>();
        public ObservableCollection<ReportFeedItem> LiveReports { get; } = new ObservableCollection<ReportFeedItem>();
        public ObservableCollection<UnitRowVm> Units { get; } = new ObservableCollection<UnitRowVm>();
        public ObservableCollection<SquadBarItem> SquadBar { get; } = new ObservableCollection<SquadBarItem>();

        public int ActiveCount => ActiveIncidents.Count;
        public int ArchivedCount => ArchivedIncidents.Count;
        public int PatrolCount => Units.Count(u => u.Status == UnitStatus.Patrol);

        public string DispatcherCallsign { get; set; } = "DISPATCH";
        public string DispatcherUid { get; set; } = "WINTAK-DISPATCH";

        public event Action<IncidentCotEvent>? IncidentPublished;
        public event Action<IncidentCotEvent>? IncidentFocusedOnMap;
        public event Action<double, double>? PointFocusedOnMap;

        public void FocusPointOnMap(double lat, double lon) => PointFocusedOnMap?.Invoke(lat, lon);

        public List<(UnitRowVm Unit, double DistanceMeters, string EtaText)> GetSortedVehiclesForIncident(string incidentId)
        {
            return GetSortedPatrolUnitsForIncident(incidentId)
                .Where(x => x.Unit.SquadName == "VEHICLES")
                .ToList();
        }

        public void AddDispatcherNote(string incidentId, string noteText)
        {
            var trimmed = noteText?.Trim();
            if (string.IsNullOrWhiteSpace(trimmed)) return;
            MutateIncident(incidentId, (cur, now) =>
            {
                cur.TimeUtc = now;
                cur.StartUtc = now;
                cur.StaleUtc = IncidentCotEvent.ComputeStaleUtc(now, cur.Incident.State);
                cur.Incident.UpdatedAtUtc = now;
                cur.Incident.Logs.Add(new IncidentLogEntry
                {
                    Time = CotXmlSerializer.FormatUtc(now),
                    Unit = DispatcherCallsign,
                    Text = trimmed!
                });
            });
        }

        private void RebuildSquadBar()
        {
            var ru = LocalizationService.Instance.IsRussian;
            var items = new List<SquadBarItem>();
            lock (_sync)
            {
                var groups = _unitMap.Values
                    .Where(u => u.SquadName != "SOLO" && u.SquadName != "VEHICLES")
                    .GroupBy(u => u.SquadName, StringComparer.OrdinalIgnoreCase)
                    .OrderBy(g => g.Key, StringComparer.OrdinalIgnoreCase);

                foreach (var g in groups)
                {
                    var list = g.ToList();
                    var free = list.Count(u => u.Status == UnitStatus.Patrol);
                    var assigned = list.Where(u => u.Status == UnitStatus.Assigned).ToList();
                    var lead = list.FirstOrDefault(u => u.Model.Point.Lat != 0 || u.Model.Point.Lon != 0) ?? list[0];

                    string summary;
                    string dot;
                    if (assigned.Count > 0)
                    {
                        var incId = assigned.Select(u => u.Model.DispatchUnit.IncidentId).FirstOrDefault(id => !string.IsNullOrWhiteSpace(id)) ?? "";
                        summary = ru
                            ? $"{g.Key}: {assigned.Count}/{list.Count} на {incId}"
                            : $"{g.Key}: {assigned.Count}/{list.Count} on {incId}";
                        dot = "#F5A52D";
                    }
                    else if (free > 0)
                    {
                        summary = ru ? $"{g.Key}: {free} своб." : $"{g.Key}: {free} free";
                        dot = "#41DC78";
                    }
                    else
                    {
                        summary = ru ? $"{g.Key}: {list.Count} неакт." : $"{g.Key}: {list.Count} off";
                        dot = "#6E7681";
                    }

                    items.Add(new SquadBarItem
                    {
                        SquadName = g.Key,
                        SummaryText = summary,
                        DotColorHex = dot,
                        LeadLat = lead.Model.Point.Lat,
                        LeadLon = lead.Model.Point.Lon
                    });
                }
            }

            SquadBar.Clear();
            foreach (var it in items) SquadBar.Add(it);
        }

        public string ActiveFilter
        {
            get => _activeFilter;
            set
            {
                if (_activeFilter == value) return;
                _activeFilter = value;
                OnPropertyChanged();
                RebuildVisibleIncidents();
            }
        }

        public IncidentCardVm? SelectedIncident
        {
            get => _selectedIncident;
            set
            {
                if (_selectedIncident != null) _selectedIncident.IsSelected = false;
                _selectedIncident = value;
                if (_selectedIncident != null) _selectedIncident.IsSelected = true;
                OnPropertyChanged();
                RecalculateUnitDistances();
                if (_selectedIncident != null)
                    IncidentFocusedOnMap?.Invoke(_selectedIncident.Model);
            }
        }

        private const int MaxStoredIncidents = 500;

        public void UpsertRemoteIncident(IncidentCotEvent evt)
        {
            var maxFuture = DateTimeOffset.UtcNow.AddMinutes(5);
            if (evt.EffectiveUpdatedAtUtc > maxFuture)
            {
                if (evt.TimeUtc > maxFuture) evt.TimeUtc = maxFuture;
                evt.Incident.UpdatedAtUtc = maxFuture;
            }

            RunOnUi(() =>
            {
                IncidentCotEvent finalModel;
                lock (_sync)
                {
                    if (_incidentMap.TryGetValue(evt.Incident.Id, out var existing))
                    {
                        finalModel = IncidentConflictResolver.Resolve(existing.Model, evt);
                        existing.Model = finalModel;
                    }
                    else
                    {
                        if (_incidentMap.Count >= MaxStoredIncidents)
                        {
                            var oldestClosed = _incidentMap.Values
                                .Where(c => c.Model.Incident.State == IncidentState.Closed)
                                .OrderBy(c => c.Model.EffectiveUpdatedAtUtc)
                                .FirstOrDefault();
                            if (oldestClosed != null)
                                _incidentMap.Remove(oldestClosed.Model.Incident.Id);
                            else
                                return;
                        }
                        finalModel = evt;
                        _incidentMap[evt.Incident.Id] = new IncidentCardVm(evt, ResolveCallsign, FormatAssignedSummary);
                        if (!_isLoadingFromDisk && evt.Incident.Priority == IncidentPriority.Emergency && evt.Incident.State != IncidentState.Closed)
                            PlayAlertSound(urgent: true);
                    }
                }
                IngestReportFeed(finalModel);
                RebuildVisibleIncidents();
                RecalculateUnitDistances();
                if (!_isLoadingFromDisk) SavePersistedIncidents();
            });
        }

        private static void PlayAlertSound(bool urgent)
        {
            try
            {
                if (urgent) SystemSounds.Hand.Play();
                else SystemSounds.Exclamation.Play();
            }
            catch
            {
                // Ignore if audio device unavailable
            }
        }

        private void SavePersistedIncidents()
        {
            try
            {
                List<IncidentCotEvent> snapshot;
                lock (_sync)
                {
                    snapshot = _incidentMap.Values.Select(v => v.Model).ToList();
                }
                var root = new XElement("tak_dispatch_store");
                foreach (var inc in snapshot)
                {
                    var xml = CotXmlSerializer.SerializeIncidentEvent(inc);
                    var doc = XDocument.Parse(xml);
                    if (doc.Root != null) root.Add(doc.Root);
                }
                File.WriteAllText(_persistPath, new XDocument(root).ToString(), Encoding.UTF8);
            }
            catch
            {
                // Non-fatal persistence error
            }
        }

        private void LoadPersistedIncidents()
        {
            if (!File.Exists(_persistPath)) return;
            _isLoadingFromDisk = true;
            try
            {
                var doc = XDocument.Load(_persistPath);
                if (doc.Root == null) return;
                foreach (var evEl in doc.Root.Elements("event"))
                {
                    var parsed = CotXmlSerializer.ParseIncidentEvent(evEl.ToString());
                    if (parsed != null) UpsertRemoteIncident(parsed);
                }
            }
            catch
            {
                // Ignore corrupted store
            }
            finally
            {
                _isLoadingFromDisk = false;
            }
        }

        private void IngestReportFeed(IncidentCotEvent evt)
        {
            foreach (var log in evt.Incident.Logs)
            {
                var key = $"{evt.Incident.Id}|{log.Time}|{log.Unit}|{log.Text}";
                if (!_seenFeedKeys.Add(key)) continue;

                var upper = (log.Text ?? string.Empty).ToUpperInvariant();
                var isAlert = upper.Contains("КОНТАКТ") || upper.Contains("SOS") || upper.Contains("ПОМОЩЬ");
                if (!_isLoadingFromDisk && isAlert)
                    PlayAlertSound(urgent: upper.Contains("КОНТАКТ") || upper.Contains("SOS"));

                var hex = upper.Contains("КОНТАКТ") || upper.Contains("SOS") ? "#FF5252"
                    : upper.Contains("ПОМОЩЬ") ? "#F5A52D"
                    : upper.Contains("ЧИСТО") ? "#41DC78"
                    : "#93C5FD";

                var shortTime = log.Time.Length >= 19 && log.Time[10] == 'T'
                    ? log.Time.Substring(11, 8)
                    : log.Time;

                LiveReports.Insert(0, new ReportFeedItem
                {
                    Time = shortTime,
                    IncidentId = evt.Incident.Id,
                    Unit = log.Unit,
                    Text = log.Text ?? string.Empty,
                    AccentHex = hex
                });
                while (LiveReports.Count > 100)
                    LiveReports.RemoveAt(LiveReports.Count - 1);
            }
        }

        public void UpsertRemoteUnit(UnitCotEvent evt)
        {
            if (string.IsNullOrWhiteSpace(evt.Uid)) return;
            RunOnUi(() =>
            {
                lock (_sync)
                {
                    if (_unitMap.TryGetValue(evt.Uid, out var existing))
                    {
                        existing.Model = evt;
                    }
                    else
                    {
                        var vm = new UnitRowVm(evt);
                        _unitMap[evt.Uid] = vm;
                        Units.Add(vm);
                    }
                }
                RecalculateUnitDistances();
                RebuildSquadBar();
            });
        }

        public void UpsertFriendlySaBeacon(string? uid, string? rawXml)
        {
            if (string.IsNullOrWhiteSpace(uid) || string.IsNullOrWhiteSpace(rawXml)) return;
            try
            {
                var doc = System.Xml.Linq.XDocument.Parse(rawXml!);
                var root = doc.Root;
                if (root == null) return;
                var detail = root.Element("detail");
                var callsign = (string?)detail?.Element("contact")?.Attribute("callsign");
                var pointEl = root.Element("point");
                double.TryParse((string?)pointEl?.Attribute("lat"), System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out var lat);
                double.TryParse((string?)pointEl?.Attribute("lon"), System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out var lon);
                var groupEl = detail?.Element("__group");
                var teamName = (string?)groupEl?.Attribute("name");
                var teamRole = (string?)groupEl?.Attribute("role");
                int? battery = null;
                if (int.TryParse((string?)detail?.Element("status")?.Attribute("battery"), out var bat)) battery = bat;

                RunOnUi(() =>
                {
                    lock (_sync)
                    {
                        if (_unitMap.TryGetValue(uid!, out var existing))
                        {
                            // Preserve existing DispatchUnit status from <dispatch_unit>, refresh coords/ping/battery
                            var updated = new UnitCotEvent
                            {
                                Uid = uid!,
                                Type = (string?)root.Attribute("type") ?? existing.Model.Type,
                                TimeUtc = DateTimeOffset.UtcNow,
                                StartUtc = DateTimeOffset.UtcNow,
                                StaleUtc = DateTimeOffset.UtcNow.AddMinutes(5),
                                Point = new GeoPoint { Lat = lat, Lon = lon },
                                Callsign = !string.IsNullOrWhiteSpace(callsign) ? callsign : existing.Model.Callsign,
                                TeamName = !string.IsNullOrWhiteSpace(teamName) ? teamName : existing.Model.TeamName,
                                TeamRole = !string.IsNullOrWhiteSpace(teamRole) ? teamRole : existing.Model.TeamRole,
                                DispatchUnit = new DispatchUnit
                                {
                                    Status = existing.Model.DispatchUnit.Status,
                                    IncidentId = existing.Model.DispatchUnit.IncidentId,
                                    AlertRadiusMeters = existing.Model.DispatchUnit.AlertRadiusMeters,
                                    Battery = battery ?? existing.Model.DispatchUnit.Battery
                                }
                            };
                            existing.Model = updated;
                        }
                        else
                        {
                            var vm = new UnitRowVm(new UnitCotEvent
                            {
                                Uid = uid!,
                                Type = (string?)root.Attribute("type") ?? "a-f-G-U-C",
                                TimeUtc = DateTimeOffset.UtcNow,
                                StartUtc = DateTimeOffset.UtcNow,
                                StaleUtc = DateTimeOffset.UtcNow.AddMinutes(5),
                                Point = new GeoPoint { Lat = lat, Lon = lon },
                                Callsign = callsign,
                                TeamName = teamName,
                                TeamRole = teamRole,
                                DispatchUnit = new DispatchUnit
                                {
                                    Status = UnitStatus.Patrol,
                                    Battery = battery
                                }
                            });
                            _unitMap[uid!] = vm;
                            Units.Add(vm);
                        }
                    }
                    RecalculateUnitDistances();
                    RebuildSquadBar();
                });
            }
            catch
            {
                // Ignore malformed SA packets
            }
        }

        public IncidentCotEvent CreateDispatcherIncident(
            string category,
            IncidentPriority priority,
            double lat,
            double lon,
            string notes,
            string? linkedUid = null,
            IEnumerable<string>? assignedUnits = null)
        {
            var now = DateTimeOffset.UtcNow;
            var id = $"INC-{++_counter}";
            var units = (assignedUnits ?? Array.Empty<string>()).Where(u => !string.IsNullOrWhiteSpace(u)).Distinct().ToList();
            var state = units.Count > 0 ? IncidentState.EnRoute : IncidentState.Pending;

            var evt = new IncidentCotEvent
            {
                Uid = IncidentCotEvent.BuildUid(id),
                Type = IncidentCotEvent.ResolveCotType(priority, state),
                TimeUtc = now,
                StartUtc = now,
                StaleUtc = IncidentCotEvent.ComputeStaleUtc(now, state),
                How = "h-g-i-g-o",
                Point = new GeoPoint { Lat = lat, Lon = lon },
                Callsign = $"{id}: {category}",
                Incident = new DispatchIncident
                {
                    Id = id,
                    Category = category,
                    Priority = priority,
                    State = state,
                    CreatorUid = DispatcherUid,
                    LinkedUid = linkedUid,
                    AssignedUnits = units,
                    CreatedAtUtc = now,
                    UpdatedAtUtc = now,
                    Notes = notes,
                    Logs = new List<IncidentLogEntry>
                    {
                        new IncidentLogEntry
                        {
                            Time = CotXmlSerializer.FormatUtc(now),
                            Unit = DispatcherCallsign,
                            Text = units.Count > 0
                                ? $"Создан диспетчером, назначены: {string.Join(", ", units)}"
                                : "Создан диспетчером"
                        }
                    }
                }
            };

            UpsertRemoteIncident(evt);
            IncidentPublished?.Invoke(evt);
            return evt;
        }

        public void ApproveIncident(string incidentId)
        {
            MutateIncident(incidentId, (cur, now) =>
            {
                cur.TimeUtc = now;
                cur.StartUtc = now;
                cur.StaleUtc = IncidentCotEvent.ComputeStaleUtc(now, IncidentState.Pending);
                cur.Incident.State = IncidentState.Pending;
                cur.Incident.UpdatedAtUtc = now;
                cur.Incident.Logs.Add(new IncidentLogEntry
                {
                    Time = CotXmlSerializer.FormatUtc(now),
                    Unit = DispatcherCallsign,
                    Text = "Подтверждено диспетчером"
                });
            });
        }

        public void CloseIncident(string incidentId)
        {
            MutateIncident(incidentId, (cur, now) =>
            {
                cur.Type = IncidentCotEvent.TypeNormal;
                cur.TimeUtc = now;
                cur.StartUtc = now;
                cur.StaleUtc = IncidentCotEvent.ComputeStaleUtc(now, IncidentState.Closed);
                cur.Incident.State = IncidentState.Closed;
                cur.Incident.UpdatedAtUtc = now;
                cur.Incident.Logs.Add(new IncidentLogEntry
                {
                    Time = CotXmlSerializer.FormatUtc(now),
                    Unit = DispatcherCallsign,
                    Text = LocalizationService.Instance.IsRussian
                        ? "Принудительно закрыто диспетчером"
                        : "Force-closed by dispatcher"
                });
                lock (_sync)
                {
                    _pendingAckSince.Remove(incidentId);
                    _noAckSoundPlayed.Remove(incidentId);
                }
            });
        }

        public void RejectIncident(string incidentId)
        {
            MutateIncident(incidentId, (cur, now) =>
            {
                cur.Type = IncidentCotEvent.TypeNormal;
                cur.TimeUtc = now;
                cur.StartUtc = now;
                cur.StaleUtc = IncidentCotEvent.ComputeStaleUtc(now, IncidentState.Closed);
                cur.Incident.State = IncidentState.Closed;
                cur.Incident.UpdatedAtUtc = now;
                cur.Incident.Logs.Add(new IncidentLogEntry
                {
                    Time = CotXmlSerializer.FormatUtc(now),
                    Unit = DispatcherCallsign,
                    Text = "Отклонено диспетчером"
                });
            });
        }

        public void AssignUnits(string incidentId, IEnumerable<string> unitUids)
        {
            var toAdd = unitUids.Where(u => !string.IsNullOrWhiteSpace(u)).Distinct(StringComparer.Ordinal).ToList();
            if (toAdd.Count == 0) return;

            MutateIncident(incidentId, (cur, now) =>
            {
                foreach (var u in toAdd)
                {
                    if (!cur.Incident.AssignedUnits.Contains(u))
                        cur.Incident.AssignedUnits.Add(u);
                }
                if (cur.Incident.State == IncidentState.Pending || cur.Incident.State == IncidentState.Unverified)
                    cur.Incident.State = IncidentState.EnRoute;

                lock (_sync)
                {
                    _pendingAckSince[incidentId] = now;
                    _noAckSoundPlayed.Remove(incidentId);
                }

                cur.Type = IncidentCotEvent.ResolveCotType(cur.Incident.Priority, cur.Incident.State);
                cur.TimeUtc = now;
                cur.StartUtc = now;
                cur.StaleUtc = IncidentCotEvent.ComputeStaleUtc(now, cur.Incident.State);
                cur.Incident.UpdatedAtUtc = now;
                cur.Incident.Logs.Add(new IncidentLogEntry
                {
                    Time = CotXmlSerializer.FormatUtc(now),
                    Unit = DispatcherCallsign,
                    Text = $"Назначены: {FormatAssignedSummary(toAdd)}"
                });
            });
        }

        public void UnassignUnits(string incidentId, IEnumerable<string> unitUids)
        {
            var toRemove = new HashSet<string>(
                unitUids.Where(u => !string.IsNullOrWhiteSpace(u)),
                StringComparer.Ordinal);
            if (toRemove.Count == 0) return;

            MutateIncident(incidentId, (cur, now) =>
            {
                var removed = cur.Incident.AssignedUnits.Where(u => toRemove.Contains(u)).ToList();
                if (removed.Count == 0) return;

                cur.Incident.AssignedUnits.RemoveAll(u => toRemove.Contains(u));
                if (cur.Incident.AssignedUnits.Count == 0 && cur.Incident.State != IncidentState.Closed)
                {
                    cur.Incident.State = IncidentState.Pending;
                    lock (_sync)
                    {
                        _pendingAckSince.Remove(incidentId);
                        _noAckSoundPlayed.Remove(incidentId);
                    }
                }

                cur.Type = IncidentCotEvent.ResolveCotType(cur.Incident.Priority, cur.Incident.State);
                cur.TimeUtc = now;
                cur.StartUtc = now;
                cur.StaleUtc = IncidentCotEvent.ComputeStaleUtc(now, cur.Incident.State);
                cur.Incident.UpdatedAtUtc = now;
                cur.Incident.Logs.Add(new IncidentLogEntry
                {
                    Time = CotXmlSerializer.FormatUtc(now),
                    Unit = DispatcherCallsign,
                    Text = LocalizationService.Instance.IsRussian
                        ? $"Сняты с вызова: {FormatAssignedSummary(removed)}"
                        : $"Unassigned: {FormatAssignedSummary(removed)}"
                });

                // Immediately reflect freed units in local UI
                lock (_sync)
                {
                    foreach (var uid in removed)
                    {
                        if (_unitMap.TryGetValue(uid, out var row) && string.Equals(row.Model.DispatchUnit.IncidentId, incidentId, StringComparison.Ordinal))
                        {
                            row.Model.DispatchUnit.Status = UnitStatus.Patrol;
                            row.Model.DispatchUnit.IncidentId = null;
                            row.Model = row.Model;
                        }
                    }
                }
            });
        }

        public void MergeDuplicates(string primaryId, string duplicateId)
        {
            if (string.Equals(primaryId, duplicateId, StringComparison.Ordinal)) return;

            IncidentCotEvent? primaryModel = null;
            IncidentCotEvent? dupModel = null;
            lock (_sync)
            {
                if (_incidentMap.TryGetValue(primaryId, out var p)) primaryModel = p.Model;
                if (_incidentMap.TryGetValue(duplicateId, out var d)) dupModel = d.Model;
            }
            if (primaryModel == null || dupModel == null) return;

            var (updatedPrimary, closedDup) = IncidentConflictResolver.MergeDuplicate(
                primaryModel, dupModel, DateTimeOffset.UtcNow, DispatcherCallsign);

            UpsertRemoteIncident(updatedPrimary);
            UpsertRemoteIncident(closedDup);
            IncidentPublished?.Invoke(updatedPrimary);
            IncidentPublished?.Invoke(closedDup);
        }

        public void TickTimers()
        {
            var now = DateTimeOffset.UtcNow;
            RunOnUi(() =>
            {
                foreach (var inc in VisibleIncidents)
                {
                    inc.RefreshTimer(now);
                    bool noAck = false;
                    lock (_sync)
                    {
                        if (_pendingAckSince.TryGetValue(inc.Id, out var assignedAt))
                        {
                            // Ack received if any unit logged "Принял" or moved to ON_SCENE/CLOSED
                            var acked = inc.State == IncidentState.OnScene || inc.State == IncidentState.Closed ||
                                inc.Model.Incident.Logs.Any(l => l.Text.IndexOf("Принял", StringComparison.OrdinalIgnoreCase) >= 0);
                            if (acked)
                            {
                                _pendingAckSince.Remove(inc.Id);
                                _noAckSoundPlayed.Remove(inc.Id);
                            }
                            else if ((now - assignedAt).TotalSeconds >= 60)
                            {
                                noAck = true;
                                if (_noAckSoundPlayed.Add(inc.Id))
                                    PlayAlertSound(urgent: false);
                            }
                        }
                    }
                    inc.IsNoAckAlert = noAck;
                    // Escalation alert for unassigned approved calls (>120s) or unassigned SOS (>30s)
                    var ageSec = (now - inc.Model.Incident.CreatedAtUtc).TotalSeconds;
                    var escalated = inc.IsUnassignedApproved &&
                        ((inc.Priority == IncidentPriority.Emergency && ageSec >= 30) || ageSec >= 120);
                    inc.IsEscalationAlert = escalated;
                }
                foreach (var u in Units) u.RefreshPing(now);
            });
        }

        private void MutateIncident(string incidentId, Action<IncidentCotEvent, DateTimeOffset> mutator)
        {
            IncidentCotEvent? target = null;
            lock (_sync)
            {
                if (_incidentMap.TryGetValue(incidentId, out var vm))
                    target = vm.Model;
            }
            if (target == null) return;

            var now = DateTimeOffset.UtcNow;
            mutator(target, now);
            UpsertRemoteIncident(target);
            IncidentPublished?.Invoke(target);
        }

        private void RebuildVisibleIncidents()
        {
            List<IncidentCardVm> ordered;
            List<IncidentCardVm> allActive;
            List<IncidentCardVm> allArchived;
            lock (_sync)
            {
                allActive = _incidentMap.Values
                    .Where(v => v.IsActive)
                    .OrderByDescending(v => v.Priority)
                    .ThenByDescending(v => v.Model.Incident.CreatedAtUtc)
                    .ToList();

                allArchived = _incidentMap.Values
                    .Where(v => !v.IsActive)
                    .OrderByDescending(v => v.Model.EffectiveUpdatedAtUtc)
                    .ToList();

                IEnumerable<IncidentCardVm> query = _activeFilter == "ARCHIVE" ? allArchived : allActive;
                query = _activeFilter switch
                {
                    "UNVERIFIED" => query.Where(v => v.State == IncidentState.Unverified),
                    "UNASSIGNED" => query.Where(v => v.IsUnassignedApproved),
                    "ASSIGNED" => query.Where(v => v.HasAssignedUnits && v.IsActive),
                    "EMERGENCY" => query.Where(v => v.Priority == IncidentPriority.Emergency),
                    "ACTIVE" => query.Where(v => v.State == IncidentState.EnRoute || v.State == IncidentState.OnScene),
                    _ => query
                };
                ordered = query.ToList();
            }

            VisibleIncidents.Clear();
            foreach (var item in ordered)
                VisibleIncidents.Add(item);

            ActiveIncidents.Clear();
            foreach (var item in allActive)
                ActiveIncidents.Add(item);

            ArchivedIncidents.Clear();
            foreach (var item in allArchived)
                ArchivedIncidents.Add(item);

            OnPropertyChanged(nameof(ActiveCount));
            OnPropertyChanged(nameof(ArchivedCount));
            OnPropertyChanged(nameof(PatrolCount));
        }

        private void RecalculateUnitDistances()
        {
            var target = _selectedIncident?.Model.Point;
            var ru = LocalizationService.Instance.IsRussian;
            foreach (var u in Units)
            {
                if (target == null)
                {
                    u.DistanceText = "—";
                    u.EtaText = "—";
                }
                else
                {
                    var m = HaversineMeters(u.Model.Point.Lat, u.Model.Point.Lon, target.Lat, target.Lon);
                    u.DistanceText = m >= 1000.0 ? $"{m / 1000.0:F1} {(ru ? "км" : "km")}" : $"{m:F0} {(ru ? "м" : "m")}";
                    u.EtaText = EtaCalculator.FormatEta(EtaCalculator.EstimateEta(m, u.Model.SpeedMps), ru);
                }
            }
        }

        public static double HaversineMeters(double lat1, double lon1, double lat2, double lon2)
        {
            const double R = 6371000.0;
            double dLat = (lat2 - lat1) * Math.PI / 180.0;
            double dLon = (lon2 - lon1) * Math.PI / 180.0;
            double a = Math.Sin(dLat / 2) * Math.Sin(dLat / 2)
                + Math.Cos(lat1 * Math.PI / 180.0) * Math.Cos(lat2 * Math.PI / 180.0)
                * Math.Sin(dLon / 2) * Math.Sin(dLon / 2);
            return 2 * R * Math.Atan2(Math.Sqrt(a), Math.Sqrt(1 - a));
        }

        private static void RunOnUi(Action action)
        {
            var disp = Application.Current?.Dispatcher;
            if (disp == null || disp.CheckAccess())
                action();
            else
                disp.BeginInvoke(action);
        }

        public event PropertyChangedEventHandler? PropertyChanged;
        private void OnPropertyChanged([CallerMemberName] string? name = null) =>
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
    }
}

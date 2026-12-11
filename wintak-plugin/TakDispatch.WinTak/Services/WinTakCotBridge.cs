using System;
using System.Collections.Generic;
using System.Xml;
using TakDispatch.Core.Models;
using TakDispatch.Core.Xml;
using TAKEngine.Core;
using WinTak.Common.CoT;
using WinTak.Common.Services;
using WinTak.CursorOnTarget.Services;
using WinTak.Display;

namespace TakDispatch.WinTak.Services
{
    public sealed class WinTakCotBridge : IDisposable
    {
        private readonly ICotMessageReceiver _receiver;
        private readonly ICotMessageSender _sender;
        private readonly ICommunicationService _comms;
        private readonly IMapViewController _mapController;
        private readonly DispatcherStateService _state;
        private readonly OfflineQueueRepository _offlineQueue = new OfflineQueueRepository();
        private readonly List<string> _activeHighlightLineUids = new List<string>();
        private bool _attached;

        public WinTakCotBridge(
            ICotMessageReceiver receiver,
            ICotMessageSender sender,
            ICommunicationService comms,
            IMapViewController mapController,
            DispatcherStateService state)
        {
            _receiver = receiver;
            _sender = sender;
            _comms = comms;
            _mapController = mapController;
            _state = state;
        }

        public void Start()
        {
            if (_attached) return;
            _attached = true;
            _receiver.PreviewMessageReceived += OnCotMessageReceived;
            _receiver.MessageReceived += OnCotMessageReceived;
            _state.IncidentPublished += PublishIncident;
            _state.IncidentFocusedOnMap += FocusIncidentOnMap;
            _state.PointFocusedOnMap += FocusPointOnMap;
        }

        public void Dispose()
        {
            if (!_attached) return;
            _attached = false;
            _receiver.PreviewMessageReceived -= OnCotMessageReceived;
            _receiver.MessageReceived -= OnCotMessageReceived;
            _state.IncidentPublished -= PublishIncident;
            _state.IncidentFocusedOnMap -= FocusIncidentOnMap;
            _state.PointFocusedOnMap -= FocusPointOnMap;
        }

        private void OnCotMessageReceived(object? sender, CoTMessageArgument args)
        {
            var rawXml = args?.Message?.OuterXml;
            if (string.IsNullOrWhiteSpace(rawXml)) return;

            if (rawXml!.IndexOf("dispatch_incident", StringComparison.Ordinal) >= 0)
            {
                var parsed = CotXmlSerializer.ParseIncidentEvent(rawXml);
                if (parsed != null)
                    _state.UpsertRemoteIncident(parsed);
            }
            else if (rawXml.IndexOf("dispatch_unit", StringComparison.Ordinal) >= 0)
            {
                var parsed = CotXmlSerializer.ParseUnitEvent(rawXml);
                if (parsed != null)
                    _state.UpsertRemoteUnit(parsed);
            }
            else if (rawXml.IndexOf("__video", StringComparison.Ordinal) >= 0)
            {
                TryIngestUasVideo(args?.Uid, rawXml);
            }
            else if (!string.IsNullOrWhiteSpace(args?.Type) && args!.Type.StartsWith("a-f-", StringComparison.OrdinalIgnoreCase))
            {
                _state.UpsertFriendlySaBeacon(args.Uid, args.Message?.OuterXml);
            }
        }

        private void TryIngestUasVideo(string? uid, string rawXml)
        {
            if (string.IsNullOrWhiteSpace(uid)) return;
            try
            {
                var doc = System.Xml.Linq.XDocument.Parse(rawXml);
                var root = doc.Root;
                var videoEl = root?.Element("detail")?.Element("__video");
                var url = (string?)videoEl?.Attribute("url") ?? (string?)videoEl?.Element("ConnectionEntry")?.Attribute("address");
                if (string.IsNullOrWhiteSpace(url)) return;
                var pt = root?.Element("point");
                double.TryParse((string?)pt?.Attribute("lat"), System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out var lat);
                double.TryParse((string?)pt?.Attribute("lon"), System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out var lon);
                _state.UpsertUasVideoFeed(uid!, lat, lon, url!);
            }
            catch { }
        }

        public void PublishIncident(IncidentCotEvent evt)
        {
            var xml = CotXmlSerializer.SerializeIncidentEvent(evt, _state.CompactMeshMode);
            try
            {
                var doc = new XmlDocument();
                doc.LoadXml(xml);
                _sender.SendInternal(doc);
                _comms.BroadcastCot(doc);
                if (evt.Incident.AssignedUnits.Count > 0)
                {
                    _comms.SendCot(new List<string>(evt.Incident.AssignedUnits), doc);
                }
                if (!_state.CompactMeshMode && evt.Incident.Logs.Count > 0)
                {
                    BroadcastGeoChatMirror(evt);
                }
                if (evt.Incident.State == IncidentState.Closed)
                {
                    BroadcastForceDeleteMarker(evt.Uid);
                }
                FlushOfflineQueue();
            }
            catch
            {
                _offlineQueue.Enqueue(xml);
            }
        }

        private static XmlDocument ToXmlDocument(System.Xml.Linq.XElement element)
        {
            var doc = new XmlDocument { XmlResolver = null };
            using var reader = element.CreateReader();
            doc.Load(reader);
            return doc;
        }

        private void BroadcastForceDeleteMarker(string targetUid)
        {
            if (string.IsNullOrWhiteSpace(targetUid) ||
                !targetUid.StartsWith(IncidentCotEvent.UidPrefix, StringComparison.Ordinal))
                return;
            try
            {
                var now = DateTimeOffset.UtcNow;
                var delUid = $"DELETE-{Guid.NewGuid():N}";
                var root = new System.Xml.Linq.XElement("event",
                    new System.Xml.Linq.XAttribute("version", "2.0"),
                    new System.Xml.Linq.XAttribute("uid", delUid),
                    new System.Xml.Linq.XAttribute("type", "t-x-d-d"),
                    new System.Xml.Linq.XAttribute("time", CotXmlSerializer.FormatUtc(now)),
                    new System.Xml.Linq.XAttribute("start", CotXmlSerializer.FormatUtc(now)),
                    new System.Xml.Linq.XAttribute("stale", CotXmlSerializer.FormatUtc(now.AddSeconds(30))),
                    new System.Xml.Linq.XAttribute("how", "h-g-i-g-o"),
                    new System.Xml.Linq.XElement("point",
                        new System.Xml.Linq.XAttribute("lat", "0"),
                        new System.Xml.Linq.XAttribute("lon", "0"),
                        new System.Xml.Linq.XAttribute("hae", "0"),
                        new System.Xml.Linq.XAttribute("ce", "9999999"),
                        new System.Xml.Linq.XAttribute("le", "9999999")),
                    new System.Xml.Linq.XElement("detail",
                        new System.Xml.Linq.XElement("link",
                            new System.Xml.Linq.XAttribute("uid", targetUid),
                            new System.Xml.Linq.XAttribute("relation", "none"),
                            new System.Xml.Linq.XAttribute("type", "none")),
                        new System.Xml.Linq.XElement("__forcedelete")));
                var doc = ToXmlDocument(root);
                _sender.SendInternal(doc);
                _comms.BroadcastCot(doc);
            }
            catch { }
        }

        private void BroadcastGeoChatMirror(IncidentCotEvent evt)
        {
            try
            {
                var lastLog = evt.Incident.Logs[evt.Incident.Logs.Count - 1];
                var now = DateTimeOffset.UtcNow;
                var chatUid = $"GeoChat.{_state.DispatcherUid}.All Chat Rooms.{Guid.NewGuid():N}";
                var inv = System.Globalization.CultureInfo.InvariantCulture;
                var msg = $"[TAK CAD {evt.Incident.Id}] {lastLog.Unit}: {lastLog.Text}";
                var root = new System.Xml.Linq.XElement("event",
                    new System.Xml.Linq.XAttribute("version", "2.0"),
                    new System.Xml.Linq.XAttribute("uid", chatUid),
                    new System.Xml.Linq.XAttribute("type", "b-t-f"),
                    new System.Xml.Linq.XAttribute("time", CotXmlSerializer.FormatUtc(now)),
                    new System.Xml.Linq.XAttribute("start", CotXmlSerializer.FormatUtc(now)),
                    new System.Xml.Linq.XAttribute("stale", CotXmlSerializer.FormatUtc(now.AddMinutes(10))),
                    new System.Xml.Linq.XAttribute("how", "h-g-i-g-o"),
                    new System.Xml.Linq.XElement("point",
                        new System.Xml.Linq.XAttribute("lat", evt.Point.Lat.ToString(inv)),
                        new System.Xml.Linq.XAttribute("lon", evt.Point.Lon.ToString(inv)),
                        new System.Xml.Linq.XAttribute("hae", "0"),
                        new System.Xml.Linq.XAttribute("ce", "9999999"),
                        new System.Xml.Linq.XAttribute("le", "9999999")),
                    new System.Xml.Linq.XElement("detail",
                        new System.Xml.Linq.XElement("__chat",
                            new System.Xml.Linq.XAttribute("id", "All Chat Rooms"),
                            new System.Xml.Linq.XAttribute("chatroom", "All Chat Rooms"),
                            new System.Xml.Linq.XAttribute("senderCallsign", _state.DispatcherCallsign ?? "DISPATCH")),
                        new System.Xml.Linq.XElement("remarks",
                            new System.Xml.Linq.XAttribute("source", _state.DispatcherUid ?? "WINTAK"),
                            new System.Xml.Linq.XAttribute("to", "All Chat Rooms"),
                            new System.Xml.Linq.XAttribute("time", CotXmlSerializer.FormatUtc(now)),
                            msg)));
                var doc = ToXmlDocument(root);
                _comms.BroadcastCot(doc);
            }
            catch { }
        }

        public void FlushOfflineQueue()
        {
            foreach (var item in _offlineQueue.PeekChronological(50))
            {
                try
                {
                    var doc = new XmlDocument();
                    doc.LoadXml(item.Value);
                    _comms.BroadcastCot(doc);
                    _offlineQueue.Remove(item.Key);
                }
                catch
                {
                    break;
                }
            }
        }

        public void FocusPointOnMap(double lat, double lon)
        {
            try
            {
                if (lat == 0 && lon == 0) return;
                _mapController.LookAt(new TAKEngine.Core.GeoPoint(lat, lon), true);
            }
            catch { }
        }

        public void FocusIncidentOnMap(IncidentCotEvent evt)
        {
            try
            {
                var target = new TAKEngine.Core.GeoPoint(evt.Point.Lat, evt.Point.Lon);
                _mapController.LookAt(target, true);
                RenderHighlightLines(evt);
            }
            catch
            {
                // Ignore if map is not initialized yet
            }
        }

        private void RenderHighlightLines(IncidentCotEvent evt)
        {
            var now = DateTimeOffset.UtcNow;
            // Expire previous local highlight vectors
            foreach (var oldUid in _activeHighlightLineUids)
            {
                try
                {
                    var expireEl = new System.Xml.Linq.XElement("event",
                        new System.Xml.Linq.XAttribute("version", "2.0"),
                        new System.Xml.Linq.XAttribute("uid", oldUid),
                        new System.Xml.Linq.XAttribute("type", "u-d-f"),
                        new System.Xml.Linq.XAttribute("time", CotXmlSerializer.FormatUtc(now)),
                        new System.Xml.Linq.XAttribute("start", CotXmlSerializer.FormatUtc(now)),
                        new System.Xml.Linq.XAttribute("stale", CotXmlSerializer.FormatUtc(now.AddMinutes(-5))),
                        new System.Xml.Linq.XAttribute("how", "h-e"),
                        new System.Xml.Linq.XElement("point",
                            new System.Xml.Linq.XAttribute("lat", "0"),
                            new System.Xml.Linq.XAttribute("lon", "0"),
                            new System.Xml.Linq.XAttribute("hae", "0"),
                            new System.Xml.Linq.XAttribute("ce", "9999999"),
                            new System.Xml.Linq.XAttribute("le", "9999999")),
                        new System.Xml.Linq.XElement("detail"));
                    _sender.SendInternal(ToXmlDocument(expireEl));
                }
                catch { }
            }
            _activeHighlightLineUids.Clear();

            var colorInt = evt.Incident.Priority == IncidentPriority.Emergency ? -65536 : -12877066; // Red or Tactical Blue
            var inv = System.Globalization.CultureInfo.InvariantCulture;
            foreach (var unitUid in evt.Incident.AssignedUnits)
            {
                var unitPt = _state.GetUnitPoint(unitUid);
                if (unitPt == null || (unitPt.Lat == 0 && unitPt.Lon == 0)) continue;

                var lineUid = $"DISPATCH-LINE-{evt.Incident.Id}-{unitUid}";
                var lineEl = new System.Xml.Linq.XElement("event",
                    new System.Xml.Linq.XAttribute("version", "2.0"),
                    new System.Xml.Linq.XAttribute("uid", lineUid),
                    new System.Xml.Linq.XAttribute("type", "u-d-f"),
                    new System.Xml.Linq.XAttribute("time", CotXmlSerializer.FormatUtc(now)),
                    new System.Xml.Linq.XAttribute("start", CotXmlSerializer.FormatUtc(now)),
                    new System.Xml.Linq.XAttribute("stale", CotXmlSerializer.FormatUtc(now.AddMinutes(3))),
                    new System.Xml.Linq.XAttribute("how", "h-e"),
                    new System.Xml.Linq.XElement("point",
                        new System.Xml.Linq.XAttribute("lat", evt.Point.Lat.ToString(inv)),
                        new System.Xml.Linq.XAttribute("lon", evt.Point.Lon.ToString(inv)),
                        new System.Xml.Linq.XAttribute("hae", "0"),
                        new System.Xml.Linq.XAttribute("ce", "10"),
                        new System.Xml.Linq.XAttribute("le", "10")),
                    new System.Xml.Linq.XElement("detail",
                        new System.Xml.Linq.XElement("contact",
                            new System.Xml.Linq.XAttribute("callsign", $"{evt.Incident.Id} → {_state.ResolveCallsign(unitUid)}")),
                        new System.Xml.Linq.XElement("link",
                            new System.Xml.Linq.XAttribute("point", $"{evt.Point.Lat.ToString(inv)},{evt.Point.Lon.ToString(inv)}")),
                        new System.Xml.Linq.XElement("link",
                            new System.Xml.Linq.XAttribute("point", $"{unitPt.Lat.ToString(inv)},{unitPt.Lon.ToString(inv)}")),
                        new System.Xml.Linq.XElement("strokeColor", new System.Xml.Linq.XAttribute("value", colorInt)),
                        new System.Xml.Linq.XElement("strokeWeight", new System.Xml.Linq.XAttribute("value", "3.0"))));
                try
                {
                    _sender.SendInternal(ToXmlDocument(lineEl));
                    _activeHighlightLineUids.Add(lineUid);
                }
                catch { }
            }
        }
    }
}

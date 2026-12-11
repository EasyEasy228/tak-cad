"""CoT XML builders and lightweight parser strictly matching docs/cot-schema.md."""

from __future__ import annotations

import uuid
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from typing import Dict, List, Optional

ISO_UTC_FMT = "%Y-%m-%dT%H:%M:%SZ"

TYPE_INCIDENT_NORMAL = "b-m-p-s-p-loc"
TYPE_INCIDENT_EMERGENCY = "b-r-f-h-c"
TYPE_GEOCHAT = "b-t-f"

# Valid MIL-STD-2525 friendly CoT types
ROLE_TYPES = {
    "infantry": "a-f-G-U-C",      # Ground Unit Combat (Infantry)
    "vehicle": "a-f-G-E-V",       # Ground Equipment Vehicle
    "uav": "a-f-A-M-F-Q",         # Air Military Fixed-wing/Drone (UAS)
}

ROLE_GROUPS = {
    "infantry": ("Cyan", "Team Member"),
    "vehicle": ("Green", "Team Lead"),
    "uav": ("Yellow", "HQ"),
}

CATEGORIES = ("CONTACT", "MEDEVAC", "PATROL", "RESCUE", "OTHER")
PRIORITIES = ("NORMAL", "URGENT", "EMERGENCY")
STATES = ("UNVERIFIED", "PENDING", "EN_ROUTE", "ON_SCENE", "CLOSED")


def utc_now() -> datetime:
    return datetime.now(timezone.utc)


def fmt_utc(dt: datetime) -> str:
    return dt.astimezone(timezone.utc).strftime(ISO_UTC_FMT)


def parse_utc(raw: Optional[str], fallback: Optional[datetime] = None) -> datetime:
    if not raw:
        return fallback or utc_now()
    try:
        return datetime.fromisoformat(raw.replace("Z", "+00:00")).astimezone(timezone.utc)
    except ValueError:
        return fallback or utc_now()


@dataclass
class LogEntry:
    time: str
    unit: str
    text: str


@dataclass
class IncidentModel:
    incident_id: str
    category: str
    priority: str
    state: str
    creator_uid: str
    lat: float
    lon: float
    callsign: str
    notes: str = ""
    linked_uid: Optional[str] = None
    assigned_units: List[str] = field(default_factory=list)
    created_at: datetime = field(default_factory=utc_now)
    updated_at: datetime = field(default_factory=utc_now)
    video_url: Optional[str] = None
    logs: List[LogEntry] = field(default_factory=list)
    medevac_title: Optional[str] = None
    medevac_freq: str = "145.500"

    @property
    def cot_uid(self) -> str:
        return f"DISPATCH-{self.incident_id}"

    @property
    def cot_type(self) -> str:
        if self.state != "CLOSED" and self.priority == "EMERGENCY":
            return TYPE_INCIDENT_EMERGENCY
        return TYPE_INCIDENT_NORMAL


def _to_xml_str(root: ET.Element) -> str:
    return ET.tostring(root, encoding="unicode", xml_declaration=False)


def build_unit_event(
    *,
    uid: str,
    callsign: str,
    role: str,
    lat: float,
    lon: float,
    hae: float = 15.0,
    speed_mps: float = 0.0,
    course_deg: float = 0.0,
    status: str = "PATROL",
    incident_id: Optional[str] = None,
    alert_radius_m: int = 1500,
    battery: int = 85,
    video_url: Optional[str] = None,
    team_name: Optional[str] = None,
    team_role: Optional[str] = None,
    now: Optional[datetime] = None,
    stale_override: Optional[datetime] = None,
) -> str:
    ts = now or utc_now()
    stale = stale_override or (ts + timedelta(minutes=5))
    cot_type = ROLE_TYPES.get(role, ROLE_TYPES["infantry"])
    default_team, default_role = ROLE_GROUPS.get(role, ("Cyan", "Team Member"))
    grp_name = team_name or default_team
    grp_role = team_role or default_role

    event = ET.Element(
        "event",
        {
            "version": "2.0",
            "uid": uid,
            "type": cot_type,
            "time": fmt_utc(ts),
            "start": fmt_utc(ts),
            "stale": fmt_utc(stale),
            "how": "m-g",
        },
    )
    ET.SubElement(
        event,
        "point",
        {
            "lat": f"{lat:.6f}",
            "lon": f"{lon:.6f}",
            "hae": f"{hae:.1f}",
            "ce": "10.0",
            "le": "10.0",
        },
    )
    detail = ET.SubElement(event, "detail")
    ET.SubElement(detail, "contact", {"callsign": callsign, "endpoint": "*:-1:stcp"})
    ET.SubElement(detail, "uid", {"Droid": callsign})
    ET.SubElement(detail, "takv", {"device": "TAK-SIM", "platform": "ATAK-CIV", "os": "13", "version": "5.8.0"})
    ET.SubElement(detail, "__group", {"name": grp_name, "role": grp_role})
    ET.SubElement(detail, "status", {"battery": str(max(0, min(100, int(battery))))})
    ET.SubElement(
        detail,
        "track",
        {"speed": f"{speed_mps:.2f}", "course": f"{course_deg % 360:.1f}"},
    )

    du_attrs = {
        "status": status,
        "alert_radius_m": str(alert_radius_m),
        "battery": str(max(0, min(100, int(battery)))),
    }
    if incident_id:
        du_attrs["incident_id"] = incident_id
    ET.SubElement(detail, "dispatch_unit", du_attrs)

    if video_url:
        ET.SubElement(detail, "__video", {"url": video_url})

    return _to_xml_str(event)


def build_incident_event(
    inc: IncidentModel,
    *,
    now: Optional[datetime] = None,
    stale_override: Optional[datetime] = None,
) -> str:
    ts = now or inc.updated_at or utc_now()
    if stale_override is not None:
        stale = stale_override
    elif inc.state == "CLOSED":
        stale = ts + timedelta(minutes=5)
    else:
        stale = ts + timedelta(hours=6)

    event = ET.Element(
        "event",
        {
            "version": "2.0",
            "uid": inc.cot_uid,
            "type": inc.cot_type,
            "time": fmt_utc(ts),
            "start": fmt_utc(ts),
            "stale": fmt_utc(stale),
            "how": "h-g-i-g-o",
        },
    )
    ET.SubElement(
        event,
        "point",
        {
            "lat": f"{inc.lat:.6f}",
            "lon": f"{inc.lon:.6f}",
            "hae": "15.0",
            "ce": "10.0",
            "le": "10.0",
        },
    )
    detail = ET.SubElement(event, "detail")
    ET.SubElement(detail, "contact", {"callsign": inc.callsign})

    di_attrs: Dict[str, str] = {
        "id": inc.incident_id,
        "category": inc.category,
        "priority": inc.priority,
        "state": inc.state,
        "creator_uid": inc.creator_uid,
        "created_at": fmt_utc(inc.created_at),
        "updated_at": fmt_utc(inc.updated_at),
    }
    if inc.linked_uid:
        di_attrs["linked_uid"] = inc.linked_uid
    if inc.assigned_units:
        unique_units = list(dict.fromkeys(u.strip() for u in inc.assigned_units if u.strip()))
        if unique_units:
            di_attrs["assigned_units"] = ",".join(unique_units)
    if inc.notes:
        di_attrs["notes"] = inc.notes
    if inc.video_url:
        di_attrs["video_url"] = inc.video_url

    di_el = ET.SubElement(detail, "dispatch_incident", di_attrs)

    if inc.logs:
        logs_el = ET.SubElement(di_el, "logs")
        for entry in inc.logs[-20:]:
            ET.SubElement(
                logs_el,
                "entry",
                {"time": entry.time, "unit": entry.unit, "text": entry.text},
            )

    if inc.priority == "EMERGENCY":
        ET.SubElement(
            detail,
            "medevac",
            {
                "title": inc.medevac_title or f"SOS {inc.callsign}",
                "freq": inc.medevac_freq,
                "urgent": "1",
                "priority": "0",
                "routine": "0",
                "equipment_none": "true",
                "security": "0",
                "hlz_marking": "3",
                "terrain_none": "true",
            },
        )

    return _to_xml_str(event)


def build_geochat_event(
    *,
    sender_uid: str,
    sender_callsign: str,
    text: str,
    lat: float,
    lon: float,
    chatroom: str = "All Chat Rooms",
    now: Optional[datetime] = None,
    stale_override: Optional[datetime] = None,
) -> str:
    ts = now or utc_now()
    stale = stale_override or (ts + timedelta(minutes=10))
    chat_uid = f"GeoChat.{sender_uid}.{chatroom}.{uuid.uuid4().hex}"

    event = ET.Element(
        "event",
        {
            "version": "2.0",
            "uid": chat_uid,
            "type": TYPE_GEOCHAT,
            "time": fmt_utc(ts),
            "start": fmt_utc(ts),
            "stale": fmt_utc(stale),
            "how": "h-g-i-g-o",
        },
    )
    ET.SubElement(
        event,
        "point",
        {
            "lat": f"{lat:.6f}",
            "lon": f"{lon:.6f}",
            "hae": "0.0",
            "ce": "9999999",
            "le": "9999999",
        },
    )
    detail = ET.SubElement(event, "detail")
    ET.SubElement(
        detail,
        "__chat",
        {
            "id": chatroom,
            "chatroom": chatroom,
            "senderCallsign": sender_callsign,
        },
    )
    remarks = ET.SubElement(
        detail,
        "remarks",
        {
            "source": sender_uid,
            "to": chatroom,
            "time": fmt_utc(ts),
        },
    )
    remarks.text = text
    return _to_xml_str(event)


def parse_incident_event(xml_text: str) -> Optional[IncidentModel]:
    """Lightweight tolerant parser for incoming <dispatch_incident> CoT XML."""
    try:
        root = ET.fromstring(xml_text)
    except ET.ParseError:
        return None

    if root.tag != "event":
        return None

    detail = root.find("detail")
    if detail is None:
        return None
    di = detail.find("dispatch_incident")
    if di is None:
        return None

    inc_id = (di.attrib.get("id") or "").strip()
    if not inc_id:
        return None

    point = root.find("point")
    try:
        lat = float(point.attrib.get("lat", "0")) if point is not None else 0.0
        lon = float(point.attrib.get("lon", "0")) if point is not None else 0.0
    except ValueError:
        lat, lon = 0.0, 0.0

    contact = detail.find("contact")
    callsign = (contact.attrib.get("callsign") if contact is not None else None) or inc_id

    assigned_raw = di.attrib.get("assigned_units", "")
    assigned = [u.strip() for u in assigned_raw.split(",") if u.strip()]

    ev_time = parse_utc(root.attrib.get("time"))
    created_at = parse_utc(di.attrib.get("created_at"), ev_time)
    updated_at = parse_utc(di.attrib.get("updated_at"), ev_time)

    logs: List[LogEntry] = []
    logs_el = di.find("logs")
    if logs_el is not None:
        for entry in logs_el.findall("entry"):
            logs.append(
                LogEntry(
                    time=entry.attrib.get("time", ""),
                    unit=entry.attrib.get("unit", ""),
                    text=entry.attrib.get("text", ""),
                )
            )

    med_el = detail.find("medevac")
    med_title = med_el.attrib.get("title") if med_el is not None else None
    med_freq = (med_el.attrib.get("freq") if med_el is not None else None) or "145.500"

    return IncidentModel(
        incident_id=inc_id,
        category=di.attrib.get("category", "OTHER"),
        priority=di.attrib.get("priority", "NORMAL").upper(),
        state=di.attrib.get("state", "PENDING").upper(),
        creator_uid=di.attrib.get("creator_uid", ""),
        lat=lat,
        lon=lon,
        callsign=callsign,
        notes=di.attrib.get("notes", ""),
        linked_uid=di.attrib.get("linked_uid") or None,
        assigned_units=assigned,
        created_at=created_at,
        updated_at=updated_at,
        video_url=di.attrib.get("video_url") or None,
        logs=logs,
        medevac_title=med_title,
        medevac_freq=med_freq,
    )


MALFORMED_SAMPLES = [
    "<event version='2.0' uid='CHAOS-TRUNC'><point lat='59.88' lon='30.99'",
    "<event version=\"2.0\" uid=\"CHAOS-BAD-ATTR\" type=\"b-m-p-s-p-loc\"><detail><dispatch_incident id=\"\" priority=\"UNKNOWN\" state=\"BROKEN\" /></detail></event>",
    "<event version=\"2.0\" uid=\"CHAOS-NAN\" type=\"a-f-G-U-C\"><point lat=\"NaN\" lon=\"inf\" hae=\"oops\"/><detail><dispatch_unit status=\"GHOST\" battery=\"9999\"/></detail></event>",
    "<not_an_event><garbage>&&&<<<</garbage></not_an_event>",
    "<event version=\"2.0\" uid=\"CHAOS-UNCLOSED\" type=\"b-r-f-h-c\"><detail><dispatch_incident id=\"INC-ERR\"><logs><entry text=\"unclosed\"",
]

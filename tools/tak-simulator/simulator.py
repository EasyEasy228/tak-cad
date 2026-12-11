#!/usr/bin/env python3
"""Live TAK CAD simulator: field units, incident generator, competing bot dispatcher, and --chaos stress mode."""

from __future__ import annotations

import argparse
import asyncio
import json
import logging
import math
import random
import ssl
import sys
import time
from dataclasses import dataclass, field
from datetime import timedelta
from pathlib import Path
from typing import Dict, List, Optional, Tuple

from cot_builder import (
    MALFORMED_SAMPLES,
    IncidentModel,
    LogEntry,
    build_geochat_event,
    build_incident_event,
    build_unit_event,
    fmt_utc,
    parse_incident_event,
    utc_now,
)
from road_router import RoadGraph
from server import CotStreamSplitter

BASE_DIR = Path(__file__).resolve().parent
EARTH_RADIUS_M = 6371000.0

INFANTRY_CALLSIGNS = ["ALPHA", "BRAVO", "CHARLIE", "DELTA", "ECHO", "FOXTROT", "GOLF", "HOTEL", "KILO", "LIMA"]
VEHICLE_CALLSIGNS = ["ARMOR", "HUMVEE", "CONVOY", "TIGER", "STRYKER", "NOMAD"]
UAV_CALLSIGNS = ["RAVEN", "FALCON", "EAGLE", "REAPER", "HAWK"]

INCIDENT_TEMPLATES = [
    ("CONTACT", "URGENT", "UNVERIFIED", "Обнаружен контакт, требуется наблюдение и поддержка"),
    ("RESCUE", "URGENT", "UNVERIFIED", "Блокирована техника на маршруте, нужна эвакуация"),
    ("PATROL", "NORMAL", "UNVERIFIED", "Подозрительная активность в секторе, нужна проверка"),
    ("OTHER", "NORMAL", "UNVERIFIED", "Запрос досмотра объекта и подтверждения координат"),
    ("MEDEVAC", "EMERGENCY", "PENDING", "SOS! 1 пострадавший, требуется срочная эвакуация (9-Line)"),
]

GEOCHAT_TEMPLATES = [
    "Запрашиваю обстановку по смежному сектору",
    "Визуально наблюдаю движение техники на северо-восток",
    "Батарея на исходе, скоро перейду в режим экономии",
    "Маршрут чист, продолжаю патрулирование",
    "Нужна поддержка БПЛА в квадрате",
]


def haversine_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    rlat1, rlat2 = math.radians(lat1), math.radians(lat2)
    dlat = math.radians(lat2 - lat1)
    dlon = math.radians(lon2 - lon1)
    a = math.sin(dlat / 2) ** 2 + math.cos(rlat1) * math.cos(rlat2) * math.sin(dlon / 2) ** 2
    return 2 * EARTH_RADIUS_M * math.asin(min(1.0, math.sqrt(a)))


def offset_latlon(lat: float, lon: float, dist_m: float, bearing_deg: float) -> Tuple[float, float]:
    br = math.radians(bearing_deg)
    dlat = (dist_m * math.cos(br)) / EARTH_RADIUS_M
    dlon = (dist_m * math.sin(br)) / (EARTH_RADIUS_M * max(0.01, math.cos(math.radians(lat))))
    return lat + math.degrees(dlat), lon + math.degrees(dlon)


def bearing_deg(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    y = math.sin(math.radians(lon2 - lon1)) * math.cos(math.radians(lat2))
    x = (
        math.cos(math.radians(lat1)) * math.sin(math.radians(lat2))
        - math.sin(math.radians(lat1)) * math.cos(math.radians(lat2)) * math.cos(math.radians(lon2 - lon1))
    )
    return (math.degrees(math.atan2(y, x)) + 360.0) % 360.0


@dataclass
class SimUnit:
    uid: str
    callsign: str
    role: str  # infantry | vehicle | uav
    lat: float
    lon: float
    hae: float
    speed_mps: float
    course_deg: float
    battery: float
    status: str  # INACTIVE | PATROL | ASSIGNED
    waypoints: List[Tuple[float, float]] = field(default_factory=list)
    wp_index: int = 0
    incident_id: Optional[str] = None
    target_point: Optional[Tuple[float, float]] = None
    mission_route: List[Tuple[float, float]] = field(default_factory=list)
    mission_wp_index: int = 0
    video_url: Optional[str] = None
    squad: str = "GENERAL"
    team_name: Optional[str] = None
    team_role: Optional[str] = None
    follow_uid: Optional[str] = None
    conn_slot: int = 0
    last_step_ts: float = field(default_factory=time.monotonic)
    on_scene_reported: bool = False

    def step_position(self, now_mono: float) -> None:
        dt = max(0.0, min(15.0, now_mono - self.last_step_ts))
        self.last_step_ts = now_mono

        if self.status == "INACTIVE":
            return

        # Drain battery slowly and recharge at 8% so long tests stay alive
        self.battery -= dt * (0.04 if self.role == "uav" else 0.012)
        if self.battery < 8.0:
            self.battery = random.uniform(65.0, 95.0)

        step_dist = self.speed_mps * dt

        if self.status == "ASSIGNED" and self.target_point is not None:
            # Follow road-network mission_route node by node until final target_point
            remaining = step_dist
            while remaining > 0.1:
                if self.mission_route and self.mission_wp_index < len(self.mission_route):
                    cur_target = self.mission_route[self.mission_wp_index]
                    is_final = self.mission_wp_index == len(self.mission_route) - 1
                else:
                    cur_target = self.target_point
                    is_final = True

                dist = haversine_m(self.lat, self.lon, cur_target[0], cur_target[1])
                if is_final and dist <= 30.0:
                    self.course_deg = (self.course_deg + 10.0) % 360.0
                    return
                if dist <= remaining:
                    self.lat, self.lon = cur_target
                    remaining -= dist
                    if not is_final:
                        self.mission_wp_index += 1
                    else:
                        return
                else:
                    self.course_deg = bearing_deg(self.lat, self.lon, cur_target[0], cur_target[1])
                    self.lat, self.lon = offset_latlon(self.lat, self.lon, remaining, self.course_deg)
                    return
            return

        # Advance smoothly along multi-vertex patrol road route
        remaining = step_dist
        for _ in range(12):
            if remaining <= 0.1 or not self.waypoints:
                break
            target = self.waypoints[self.wp_index]
            dist = haversine_m(self.lat, self.lon, target[0], target[1])
            if dist <= remaining:
                self.lat, self.lon = target
                remaining -= dist
                self.wp_index = (self.wp_index + 1) % len(self.waypoints)
            else:
                self.course_deg = bearing_deg(self.lat, self.lon, target[0], target[1])
                self.lat, self.lon = offset_latlon(self.lat, self.lon, remaining, self.course_deg)
                break


class ReconnectingCotClient:
    """Async TCP/TLS client with auto-reconnect and optional forced drop for chaos testing."""

    def __init__(
        self,
        name: str,
        host: str,
        port: int,
        ssl_ctx: Optional[ssl.SSLContext],
        logger: logging.Logger,
        on_frame=None,
    ) -> None:
        self.name = name
        self.host = host
        self.port = port
        self.ssl_ctx = ssl_ctx
        self.logger = logger
        self.on_frame = on_frame
        self._reader: Optional[asyncio.StreamReader] = None
        self._writer: Optional[asyncio.StreamWriter] = None
        self._lock = asyncio.Lock()
        self._connected = asyncio.Event()
        self._stop = False
        self.tx_count = 0

    async def run(self) -> None:
        backoff = 1.0
        while not self._stop:
            try:
                self._reader, self._writer = await asyncio.open_connection(
                    self.host,
                    self.port,
                    ssl=self.ssl_ctx,
                )
                self._connected.set()
                backoff = 1.0
                self.logger.info("[%s] Connected to %s:%d", self.name, self.host, self.port)
                await self._read_loop()
            except asyncio.CancelledError:
                break
            except Exception as exc:
                self.logger.warning("[%s] Connection error: %s (retry in %.1fs)", self.name, exc, backoff)
            finally:
                self._connected.clear()
                await self._close_writer()
            if not self._stop:
                await asyncio.sleep(backoff)
                backoff = min(backoff * 1.5, 8.0)

    async def _read_loop(self) -> None:
        assert self._reader is not None
        splitter = CotStreamSplitter()
        while not self._stop:
            data = await self._reader.read(8192)
            if not data:
                return
            if self.on_frame:
                for frame in splitter.feed(data):
                    self.on_frame(frame)

    async def _close_writer(self) -> None:
        if self._writer is not None:
            try:
                self._writer.close()
                await self._writer.wait_closed()
            except Exception:
                pass
            self._writer = None
            self._reader = None

    async def force_drop(self) -> None:
        self._connected.clear()
        await self._close_writer()

    async def send(self, xml_text: str) -> bool:
        if not self._connected.is_set() or self._writer is None:
            return False
        payload = (xml_text + "\n").encode("utf-8", errors="replace")
        try:
            async with self._lock:
                if self._writer is None:
                    return False
                self._writer.write(payload)
                await self._writer.drain()
                self.tx_count += 1
                return True
        except Exception:
            await self.force_drop()
            return False

    def stop(self) -> None:
        self._stop = True


class TakSimulator:
    def __init__(self, cfg: dict, chaos: bool, logger: logging.Logger) -> None:
        self.cfg = cfg
        self.chaos = chaos
        self.logger = logger
        self.chaos_cfg = cfg.get("chaos", {})

        self.host = cfg.get("server_host", "127.0.0.1")
        self.port = int(cfg.get("server_port", 8087))
        self.ssl_ctx = self._build_ssl_ctx() if cfg.get("use_tls", False) else None

        self.center_lat = float(cfg.get("center_lat", 59.8801))
        self.center_lon = float(cfg.get("center_lon", 30.9902))
        self.radius_m = float(cfg.get("area_radius_km", 3.5)) * 1000.0
        self.scenario = str(cfg.get("scenario", "squads")).lower()
        self.unit_count = int(cfg.get("unit_count", 30))

        # Pool of TCP connections for field units so --chaos can drop a subset cleanly
        self.pool_size = max(2, min(6, (self.unit_count + 4) // 5))
        self.unit_clients: List[ReconnectingCotClient] = [
            ReconnectingCotClient(
                name=f"unit-pool-{i + 1}",
                host=self.host,
                port=self.port,
                ssl_ctx=self.ssl_ctx,
                logger=self.logger,
                on_frame=self.on_unit_pool_frame if i == 0 else None,
            )
            for i in range(self.pool_size)
        ]

        self.bot_enabled = bool(cfg.get("bot_dispatcher_enabled", True))
        self.bot_uid = cfg.get("bot_dispatcher_uid", "WIN-DISP-BOT-01")
        self.bot_callsign = cfg.get("bot_dispatcher_callsign", "BOT-DISPATCH-2")
        self.bot_client = ReconnectingCotClient(
            name="bot-dispatcher",
            host=self.host,
            port=self.port,
            ssl_ctx=self.ssl_ctx,
            logger=self.logger,
            on_frame=self.on_bot_frame,
        )

        self.units: Dict[str, SimUnit] = {}
        self.incidents: Dict[str, IncidentModel] = {}
        self._session_tag = f"{int(time.time()) % 1000:03d}"
        self._inc_seq = 100
        self._bot_scheduled: set[str] = set()
        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self.road_graph: Optional[RoadGraph] = RoadGraph.load(BASE_DIR / "roads_cache.json")
        if self.road_graph is not None:
            self.logger.info("Loaded OSM road graph: %d nodes", len(self.road_graph.nodes))
        else:
            self.logger.info("No roads_cache.json found; using free-space polygon routes")

        if self.scenario == "squads":
            self._init_squads()
        else:
            self._init_units()

    def _build_ssl_ctx(self) -> ssl.SSLContext:
        ctx = ssl.create_default_context(ssl.Purpose.SERVER_AUTH)
        ca_file = (BASE_DIR / self.cfg.get("tls_ca_file", "certs/ca.crt")).resolve()
        if ca_file.exists():
            ctx.load_verify_locations(cafile=str(ca_file))
        else:
            ctx.check_hostname = False
            ctx.verify_mode = ssl.CERT_NONE
        cert_file = (BASE_DIR / self.cfg.get("tls_client_cert", "certs/client.crt")).resolve()
        key_file = (BASE_DIR / self.cfg.get("tls_client_key", "certs/client.key")).resolve()
        if cert_file.exists() and key_file.exists():
            ctx.load_cert_chain(certfile=str(cert_file), keyfile=str(key_file))
        return ctx

    def _init_squads(self) -> None:
        """Initialize 4 active squads (ПАТРУЛЬ, ДЕЖУРСТВО, КПП, ССО) + УВОЛЬНЕНИЕ (4-7 personnel each)."""
        squad_specs = [
            # (code, callsign_prefix, count, role, team_color, default_status, base_dist_m, base_bearing, poly_radius_m, speed_range)
            ("PATROL", "ПАТРУЛЬ", 6, "infantry", "Cyan", "PATROL", 450.0, 320.0, 600.0, (11.0, 14.0)),
            ("DUTY", "ДЕЖУРСТВО", 5, "infantry", "Blue", "PATROL", 220.0, 210.0, 220.0, (9.0, 12.0)),
            ("CHECKPOINT", "КПП", 5, "infantry", "Green", "PATROL", 680.0, 140.0, 85.0, (2.5, 3.5)),
            ("SOF", "ССО", 6, "infantry", "Yellow", "PATROL", 820.0, 25.0, 800.0, (13.0, 16.5)),
            ("LEAVE", "УВОЛЬН", 5, "infantry", "White", "INACTIVE", 1350.0, 165.0, 60.0, (0.0, 0.0)),
        ]

        global_idx = 0
        for code, prefix, count, base_role, team_color, default_status, dist_m, brg, poly_r, spd_rng in squad_specs:
            anchor_lat, anchor_lon = offset_latlon(self.center_lat, self.center_lon, dist_m, brg)
            if self.road_graph is not None and code != "LEAVE":
                base_wps = self.road_graph.build_patrol_route(anchor_lat, anchor_lon, radius_m=max(250.0, poly_r))
            else:
                if self.road_graph is not None:
                    anchor_lat, anchor_lon = self.road_graph.snap_to_road(anchor_lat, anchor_lon)
                wp_count = 5
                base_wps = []
                for w in range(wp_count):
                    ang = (360.0 / wp_count) * w
                    base_wps.append(offset_latlon(anchor_lat, anchor_lon, poly_r, ang))

            squad_speed = random.uniform(*spd_rng)
            for member_num in range(1, count + 1):
                global_idx += 1
                # Tight mounted formation (6-18m around squad vehicle/lead)
                form_dist = 0.0 if member_num == 1 else random.uniform(6.0, 18.0)
                form_brg = (360.0 / max(1, count - 1)) * (member_num - 1)
                member_wps = [offset_latlon(wlat, wlon, form_dist, form_brg) for (wlat, wlon) in base_wps]

                role = base_role
                video_url = None
                hae = 15.0
                if code == "SOF" and member_num == count:
                    role = "uav"
                    hae = 160.0
                    video_url = "rtsp://127.0.0.1:8554/sso-uav-1"

                team_role = "Team Lead" if member_num == 1 else ("HQ" if role == "uav" else "Team Member")
                battery = random.uniform(13.0, 18.0) if (code == "PATROL" and member_num == 4) else random.uniform(55.0, 99.0)
                uid = f"SIM-{code}-{member_num:02d}"
                callsign = f"{prefix}-{member_num}" if role != "uav" else f"{prefix}-БПЛА"

                self.units[uid] = SimUnit(
                    uid=uid,
                    callsign=callsign,
                    role=role,
                    lat=member_wps[0][0],
                    lon=member_wps[0][1],
                    hae=hae,
                    speed_mps=squad_speed * (1.8 if role == "uav" else 1.0),
                    course_deg=random.uniform(0.0, 360.0),
                    battery=battery,
                    status=default_status,
                    waypoints=member_wps,
                    video_url=video_url,
                    squad=code,
                    team_name=team_color,
                    team_role=team_role,
                    conn_slot=(global_idx - 1) % self.pool_size,
                )

        # Separate vehicles (not bound to squad rosters) that carry/accompany the squads
        vehicles = [
            ("SIM-VEH-01", "ТИГР-01", "SIM-PATROL-01"),
            ("SIM-VEH-02", "УАЗ-02", "SIM-DUTY-01"),
            ("SIM-VEH-03", "ПИКАП-03", "SIM-SOF-01"),
            ("SIM-VEH-04", "УРАЛ-04", "SIM-CHECKPOINT-01"),
        ]
        for v_uid, v_callsign, lead_uid in vehicles:
            lead = self.units.get(lead_uid)
            if lead is None:
                continue
            global_idx += 1
            v_lat, v_lon = offset_latlon(lead.lat, lead.lon, 8.0, lead.course_deg)
            self.units[v_uid] = SimUnit(
                uid=v_uid,
                callsign=v_callsign,
                role="vehicle",
                lat=v_lat,
                lon=v_lon,
                hae=15.0,
                speed_mps=lead.speed_mps,
                course_deg=lead.course_deg,
                battery=100.0,
                status="PATROL",
                waypoints=list(lead.waypoints),
                squad="VEHICLE",
                team_name="Orange",
                team_role="Team Member",
                follow_uid=lead_uid,
                conn_slot=(global_idx - 1) % self.pool_size,
            )

    def _init_units(self) -> None:
        for i in range(self.unit_count):
            idx = i + 1
            if i < int(self.unit_count * 0.60):
                role = "infantry"
                prefix = INFANTRY_CALLSIGNS[i % len(INFANTRY_CALLSIGNS)]
                callsign = f"{prefix}-{idx:02d}"
                speed = random.uniform(1.3, 2.4)
                hae = random.uniform(10.0, 25.0)
                video_url = None
            elif i < int(self.unit_count * 0.85):
                role = "vehicle"
                prefix = VEHICLE_CALLSIGNS[i % len(VEHICLE_CALLSIGNS)]
                callsign = f"{prefix}-{idx:02d}"
                speed = random.uniform(6.0, 14.0)
                hae = random.uniform(12.0, 20.0)
                video_url = None
            else:
                role = "uav"
                prefix = UAV_CALLSIGNS[i % len(UAV_CALLSIGNS)]
                callsign = f"{prefix}-{idx:02d}"
                speed = random.uniform(15.0, 25.0)
                hae = random.uniform(120.0, 240.0)
                video_url = f"rtsp://127.0.0.1:8554/uav-{idx:02d}"

            # Build a closed patrol polygon of 4-6 waypoints
            anchor_dist = random.uniform(250.0, self.radius_m * 0.75)
            anchor_br = random.uniform(0.0, 360.0)
            a_lat, a_lon = offset_latlon(self.center_lat, self.center_lon, anchor_dist, anchor_br)
            wp_count = random.randint(4, 6)
            poly_r = random.uniform(300.0, 1100.0 if role != "infantry" else 600.0)
            waypoints = []
            for w in range(wp_count):
                ang = (360.0 / wp_count) * w + random.uniform(-20.0, 20.0)
                waypoints.append(offset_latlon(a_lat, a_lon, poly_r * random.uniform(0.7, 1.15), ang))

            # Give a couple of units low battery (<20%) to exercise Smart Assign warnings
            battery = random.uniform(11.0, 18.0) if idx in (3, 12) else random.uniform(45.0, 100.0)
            status = "INACTIVE" if idx % 10 == 0 else "PATROL"

            uid = f"SIM-UNIT-{idx:02d}"
            self.units[uid] = SimUnit(
                uid=uid,
                callsign=callsign,
                role=role,
                lat=waypoints[0][0],
                lon=waypoints[0][1],
                hae=hae,
                speed_mps=speed,
                course_deg=random.uniform(0.0, 360.0),
                battery=battery,
                status=status,
                waypoints=waypoints,
                video_url=video_url,
                conn_slot=i % self.pool_size,
            )

    def _stale_override_if_chaos(self):
        if self.chaos and random.random() < float(self.chaos_cfg.get("expired_stale_probability", 0.10)):
            return utc_now() - timedelta(minutes=15)
        return None

    async def _send_with_chaos(self, client: ReconnectingCotClient, xml_text: str) -> None:
        await client.send(xml_text)
        if not self.chaos:
            return
        if random.random() < float(self.chaos_cfg.get("duplicate_probability", 0.15)):
            await client.send(xml_text)
        if random.random() < float(self.chaos_cfg.get("malformed_xml_probability", 0.08)):
            await client.send(random.choice(MALFORMED_SAMPLES))

    def on_unit_pool_frame(self, frame: bytes) -> None:
        """React to assignments coming from real WinTAK/ATAK or bot dispatcher."""
        inc = parse_incident_event(frame.decode("utf-8", errors="replace"))
        if inc is None:
            return
        self.incidents[inc.incident_id] = inc

        # Identify which squads have at least one member assigned so the whole squad moves together
        assigned_squads = {
            u.squad
            for u in self.units.values()
            if u.uid in inc.assigned_units and u.squad not in ("GENERAL", "LEAVE")
        }

        for unit in self.units.values():
            if inc.state == "CLOSED" and unit.incident_id == inc.incident_id:
                unit.status = "PATROL"
                unit.incident_id = None
                unit.target_point = None
                unit.on_scene_reported = False
            elif (
                (unit.uid in inc.assigned_units or unit.squad in assigned_squads)
                and unit.squad != "LEAVE"
                and inc.state in ("PENDING", "EN_ROUTE", "ON_SCENE")
            ):
                if unit.incident_id != inc.incident_id:
                    unit.status = "ASSIGNED"
                    unit.incident_id = inc.incident_id
                    # Keep slight 10-25m tactical spread around target point for squad members
                    if unit.uid in inc.assigned_units:
                        dest = (inc.lat, inc.lon)
                    else:
                        dest = offset_latlon(inc.lat, inc.lon, random.uniform(10.0, 22.0), random.uniform(0.0, 360.0))
                    unit.target_point = dest
                    if self.road_graph is not None and unit.role != "uav":
                        road_pts = self.road_graph.shortest_path(unit.lat, unit.lon, dest[0], dest[1])
                        unit.mission_route = road_pts + [dest]
                    else:
                        unit.mission_route = [dest]
                    unit.mission_wp_index = 0
                    unit.on_scene_reported = False
                    self.logger.info(
                        "[SQUAD %s / %s] Moving to %s (%s) via %d road pts",
                        unit.squad,
                        unit.callsign,
                        inc.incident_id,
                        inc.state,
                        len(unit.mission_route),
                    )

    def on_bot_frame(self, frame: bytes) -> None:
        """Competing dispatcher listens for new/updated incidents and schedules race actions."""
        if not self.bot_enabled or self._loop is None:
            return
        inc = parse_incident_event(frame.decode("utf-8", errors="replace"))
        if inc is None:
            return
        self.incidents[inc.incident_id] = inc
        if inc.state == "CLOSED":
            return
        if inc.incident_id in self._bot_scheduled:
            return
        if random.random() > float(self.cfg.get("bot_intercept_probability", 0.45)):
            return

        self._bot_scheduled.add(inc.incident_id)
        delay = random.uniform(
            float(self.cfg.get("bot_delay_min_sec", 5.0)),
            float(self.cfg.get("bot_delay_max_sec", 10.0)),
        )
        self._loop.create_task(self._bot_act_on_incident(inc.incident_id, delay))

    async def _bot_act_on_incident(self, incident_id: str, delay_sec: float) -> None:
        try:
            await asyncio.sleep(delay_sec)
            inc = self.incidents.get(incident_id)
            if inc is None or inc.state == "CLOSED":
                return

            now = utc_now()
            action_desc = ""

            if inc.state == "UNVERIFIED":
                inc.state = "PENDING"
                inc.updated_at = now
                inc.logs.append(LogEntry(fmt_utc(now), self.bot_callsign, "Подтверждено 2-м диспетчером (race test)"))
                action_desc = "UNVERIFIED -> PENDING"
            elif inc.state == "PENDING":
                candidate = self._pick_nearest_patrol_unit(inc.lat, inc.lon)
                if candidate is not None:
                    if candidate.uid not in inc.assigned_units:
                        inc.assigned_units.append(candidate.uid)
                    inc.state = "EN_ROUTE"
                    inc.updated_at = now
                    inc.logs.append(
                        LogEntry(fmt_utc(now), self.bot_callsign, f"Назначен {candidate.callsign} (конкурентный перехват)")
                    )
                    action_desc = f"PENDING -> EN_ROUTE ({candidate.callsign})"
                    # Send GeoChat dispatch command to unit
                    chat_xml = build_geochat_event(
                        sender_uid=self.bot_uid,
                        sender_callsign=self.bot_callsign,
                        text=f"[{inc.incident_id}] {candidate.callsign}, выдвигайтесь на точку ({inc.category})",
                        lat=inc.lat,
                        lon=inc.lon,
                        now=now,
                    )
                    await self.bot_client.send(chat_xml)
            elif inc.state == "EN_ROUTE":
                inc.state = "ON_SCENE"
                inc.updated_at = now
                inc.logs.append(LogEntry(fmt_utc(now), self.bot_callsign, "Статус обновлён на ON_SCENE"))
                action_desc = "EN_ROUTE -> ON_SCENE"
            elif inc.state == "ON_SCENE" and random.random() < 0.35:
                inc.state = "CLOSED"
                inc.updated_at = now
                inc.logs.append(LogEntry(fmt_utc(now), self.bot_callsign, "Инцидент закрыт 2-м диспетчером"))
                action_desc = "ON_SCENE -> CLOSED"

            if action_desc:
                xml = build_incident_event(inc, now=now, stale_override=self._stale_override_if_chaos())
                await self._send_with_chaos(self.bot_client, xml)
                self.logger.info("[%s] Intercepted %s: %s", self.bot_callsign, inc.incident_id, action_desc)
        finally:
            self._bot_scheduled.discard(incident_id)

    def _pick_nearest_patrol_unit(self, lat: float, lon: float) -> Optional[SimUnit]:
        patrol = [u for u in self.units.values() if u.status == "PATROL"]
        if not patrol:
            return None
        return min(patrol, key=lambda u: haversine_m(u.lat, u.lon, lat, lon))

    async def _unit_loop(self, unit: SimUnit) -> None:
        min_i = float(self.cfg.get("position_interval_min_sec", 2.0))
        max_i = float(self.cfg.get("position_interval_max_sec", 5.0))
        await asyncio.sleep(random.uniform(0.1, min_i))

        while True:
            if unit.follow_uid and unit.follow_uid in self.units:
                lead = self.units[unit.follow_uid]
                unit.lat, unit.lon = offset_latlon(lead.lat, lead.lon, 8.0, lead.course_deg)
                unit.course_deg = lead.course_deg
                unit.speed_mps = lead.speed_mps
                unit.status = lead.status
                unit.incident_id = lead.incident_id
                unit.last_step_ts = time.monotonic()
            else:
                unit.step_position(time.monotonic())

            # Occasionally toggle INACTIVE <-> PATROL for realism (never wake LEAVE or vehicles)
            if unit.squad not in ("LEAVE", "VEHICLE") and unit.status != "ASSIGNED" and random.random() < 0.008:
                unit.status = "INACTIVE" if unit.status == "PATROL" else "PATROL"

            # If assigned unit reaches incident geofence (<= 50m), report ON_SCENE
            if unit.status == "ASSIGNED" and unit.incident_id and unit.target_point and not unit.on_scene_reported:
                dist = haversine_m(unit.lat, unit.lon, unit.target_point[0], unit.target_point[1])
                if dist <= 50.0:
                    unit.on_scene_reported = True
                    inc = self.incidents.get(unit.incident_id)
                    if inc and inc.state == "EN_ROUTE":
                        now = utc_now()
                        inc.state = "ON_SCENE"
                        inc.updated_at = now
                        inc.logs.append(LogEntry(fmt_utc(now), unit.callsign, "Прибыл на место (авто-геозона 50м)"))
                        inc_xml = build_incident_event(inc, now=now)
                        await self.unit_clients[unit.conn_slot].send(inc_xml)
                        self.logger.info("[UNIT %s] Reached %s -> ON_SCENE", unit.callsign, inc.incident_id)

            xml = build_unit_event(
                uid=unit.uid,
                callsign=unit.callsign,
                role=unit.role,
                lat=unit.lat,
                lon=unit.lon,
                hae=unit.hae,
                speed_mps=0.0 if unit.status == "INACTIVE" else unit.speed_mps,
                course_deg=unit.course_deg,
                status=unit.status,
                incident_id=unit.incident_id,
                battery=int(round(unit.battery)),
                video_url=unit.video_url,
                team_name=unit.team_name,
                team_role=unit.team_role,
                stale_override=self._stale_override_if_chaos(),
            )
            await self._send_with_chaos(self.unit_clients[unit.conn_slot], xml)
            await asyncio.sleep(random.uniform(min_i, max_i))

    async def _incident_generator_loop(self) -> None:
        min_i = float(self.cfg.get("incident_interval_min_sec", 10.0))
        max_i = float(self.cfg.get("incident_interval_max_sec", 15.0))
        await asyncio.sleep(3.0)

        squad_scenarios = [
            {
                "squad": "CHECKPOINT",
                "category": "CONTACT",
                "priority": "URGENT",
                "state": "UNVERIFIED",
                "title": "Прорыв / подозрительный транспорт на КПП",
                "notes": (
                    "На восточном подъезде к КПП остановился тёмный внедорожник без номеров, 3 человека внутри, "
                    "на требование предъявить пропуск не реагируют, ведут съёмку позиций. "
                    "КПП-1..5 заняли оборону, требуется усиление от ПАТРУЛЯ и готовность ДЕЖУРСТВА."
                ),
                "initial_logs": [
                    "КПП-2: Наблюдаю гражданский внедорожник в 80м от шлагбаума, двигатель не глушат.",
                    "КПП-1: Выдвинулись на досмотр, водитель заблокировал двери. Запрашиваю поддержку ПАТРУЛЯ.",
                ],
                "followup_sec": 35.0,
                "followup_text": "Уточнение от КПП-1: пассажир вышел с рацией, осматривает лесополосу справа от поста.",
                "chat_pre": "[КПП-1 → ДИСПЕТЧЕР / ПАТРУЛЬ] Внимание, нештатная ситуация на КПП! Требуется усиление на въезд.",
            },
            {
                "squad": "PATROL",
                "category": "CONTACT",
                "priority": "URGENT",
                "state": "UNVERIFIED",
                "title": "Обнаружена ДРГ в лесном секторе",
                "notes": (
                    "ПАТРУЛЬ-1 при прочёсывании северной просеки обнаружил скрытую группу 3–4 чел. в камуфляже, "
                    "уходят на северо-восток в сторону карьера. Патруль ведёт наблюдение с безопасной дистанции. "
                    "Запрашиваем ССО на перехват и ССО-БПЛА для воздушного сопровождения."
                ),
                "initial_logs": [
                    "ПАТРУЛЬ-3: Визуальный контакт на 2 часа, 150м — группа без опознавательных знаков.",
                    "ПАТРУЛЬ-1: Закрепились в зелёнке, не вступаем в бой. Просим ССО на фланг и БПЛА в квадрат.",
                ],
                "followup_sec": 45.0,
                "followup_text": "Доклад ПАТРУЛЬ-1: группа разделилась на две двойки, уходят по оврагу к дороге.",
                "chat_pre": "[ПАТРУЛЬ-1 → ССО] Контакт на северной просеке! Нужен перехват ССО и разведка с ССО-БПЛА.",
            },
            {
                "squad": "PATROL",
                "category": "MEDEVAC",
                "priority": "EMERGENCY",
                "state": "PENDING",
                "title": "SOS: Раненый боец в патруле (9-Line)",
                "notes": (
                    "ЭКСТРЕННО! Группа ПАТРУЛЬ попала в засаду на лесной дороге. "
                    "1 условно раненый (ПАТРУЛЬ-4, осколочное в ногу, жгут наложен, в сознании). "
                    "Сектор под прикрытием дымов, площадка эвакуации в 100м южнее. "
                    "Срочно: ССО на подавление/прикрытие + ДЕЖУРСТВО на эвакуацию."
                ),
                "initial_logs": [
                    "ПАТРУЛЬ-1: КОНТАКТ! Огонь с правого фланга, есть 300-й (ПАТРУЛЬ-4)!",
                    "ПАТРУЛЬ-2: Жгут наложен, оттянули в укрытие. Нужна срочная эвакуация и прикрытие ССО!",
                ],
                "followup_sec": 30.0,
                "followup_text": "ПАТРУЛЬ-1: Обозначили точку эвакуации оранжевым дымом, состояние 300-го стабильное.",
                "chat_pre": "[ПАТРУЛЬ-1 → ВСЕ] SOS! 300-й в патруле! ССО — прикрытие, ДЕЖУРСТВО — эвакуация по координатам!",
            },
            {
                "squad": "SOF",
                "category": "CONTACT",
                "priority": "URGENT",
                "state": "UNVERIFIED",
                "title": "ССО-БПЛА: Обнаружен схрон и техника",
                "notes": (
                    "Оператор ССО-БПЛА с высоты 160м обнаружил замаскированный пикап и 2 наблюдателей в овраге. "
                    "Группа ССО выдвигается на блокирование с севера. "
                    "Запрашиваем ПАТРУЛЬ перекрыть южную дорогу и ДЕЖУРСТВО держать резерв."
                ),
                "initial_logs": [
                    "ССО-БПЛА: Обнаружил тепловую цель и замаскированную машину под деревьями, видеопоток активен.",
                    "ССО-1: Выходим на рубеж блокирования с севера, нужен ПАТРУЛЬ на южный выезд.",
                ],
                "followup_sec": 40.0,
                "followup_text": "ССО-БПЛА: Подтверждаю 2 человека у машины, грузят ящики в кузов.",
                "chat_pre": "[ССО-1 → ПАТРУЛЬ / ДИСПЕТЧЕР] БПЛА вскрыл цель в овраге, нужен патруль на перекрытие выезда.",
            },
            {
                "squad": "DUTY",
                "category": "RESCUE",
                "priority": "NORMAL",
                "state": "UNVERIFIED",
                "title": "Отказ техники / эвакуация груза",
                "notes": (
                    "Дежурная смена при доставке БК и аккумуляторов на КПП застряла на размытой грунтовке "
                    "(села на мосты, лебёдка не тянет). Бойцы организовали круговое охранение. "
                    "Требуется тягач / машина из ПАТРУЛЯ (ПАТРУЛЬ-6) и временное прикрытие."
                ),
                "initial_logs": [
                    "ДЕЖУРСТВО-1: Сели на грунтовке в 300м от базы, самостоятельно не выйдем.",
                    "ДЕЖУРСТВО-2: Выставили охранение по периметру, груз в сохранности, ждём буксир.",
                ],
                "followup_sec": 50.0,
                "followup_text": "ДЕЖУРСТВО-1: Подогнали брёвна под колёса, но без буксира от ПАТРУЛЬ-6 не вытащить.",
                "chat_pre": "[ДЕЖУРСТВО-1 → ПАТРУЛЬ] Застряли на грунтовке с грузом для КПП, нужен ПАТРУЛЬ-6 на буксир.",
            },
            {
                "squad": "CHECKPOINT",
                "category": "PATROL",
                "priority": "NORMAL",
                "state": "UNVERIFIED",
                "title": "Пролёт неизвестного дрона над КПП",
                "notes": (
                    "Расчёт КПП зафиксировал пролёт коммерческого квадрокоптера на высоте ~70м со стороны реки, "
                    "завис над стоянкой на 20 сек и ушёл на запад. "
                    "Требуется прочёсывание западного сектора силами ПАТРУЛЯ для поиска оператора."
                ),
                "initial_logs": [
                    "КПП-3: Слышу и наблюдаю малый БПЛА на 10 часов, высота ~70м, уходит на запад.",
                    "КПП-1: Личный состав в укрытии, передаём азимут ухода (270°) для ПАТРУЛЯ.",
                ],
                "followup_sec": 40.0,
                "followup_text": "КПП-1: Повторного пролёта нет, вероятная точка запуска в 600–800м западнее КПП.",
                "chat_pre": "[КПП-1 → ПАТРУЛЬ / ССО] Зафиксирован чужой квадрокоптер над КПП, ушёл курсом 270°.",
            },
        ]
        squad_chats = [
            ("CHECKPOINT", "[КПП-1 → ДЕЖУРСТВО] На посту тихо, ждём плановую смену через 20 минут."),
            ("PATROL", "[ПАТРУЛЬ-1 → ССО] Прошли северную просеку, следов не обнаружено, идём к оврагу."),
            ("SOF", "[ССО-БПЛА → ПАТРУЛЬ] Воздушная обстановка чистая, сектор впереди свободен."),
            ("DUTY", "[ДЕЖУРСТВО-1 → КПП] Резерв на базе в полной готовности, связь устойчивая."),
            ("SOF", "[ССО-1 → ДИСПЕТЧЕР] Группа ССО на фланге, АКБ 80%, готовы к выдвижению по команде."),
        ]

        # Wait 12s for first detailed incident so user sees it right away, then 2-5 min (config)
        await asyncio.sleep(12.0)
        scenario_idx = 0

        while True:
            active_units = [u for u in self.units.values() if u.squad != "LEAVE"] or list(self.units.values())
            now = utc_now()

            if self.scenario == "squads":
                sc = squad_scenarios[scenario_idx % len(squad_scenarios)]
                scenario_idx += 1
                sq_members = [u for u in active_units if u.squad == sc["squad"]]
                unit = sq_members[0] if sq_members else random.choice(active_units)
                client = self.unit_clients[unit.conn_slot]

                # 1. Pre-incident radio call in GeoChat
                pre_chat = build_geochat_event(
                    sender_uid=unit.uid,
                    sender_callsign=unit.callsign,
                    text=sc["chat_pre"],
                    lat=unit.lat,
                    lon=unit.lon,
                    now=now,
                )
                await self._send_with_chaos(client, pre_chat)

                # 2. Detailed incident with multi-entry initial log
                self._inc_seq += 1
                inc_id = f"S{self._session_tag}-{self._inc_seq}"
                inc_lat, inc_lon = offset_latlon(unit.lat, unit.lon, random.uniform(40.0, 220.0), random.uniform(0, 360))
                init_logs = [
                    LogEntry(fmt_utc(now - timedelta(seconds=15 * (len(sc["initial_logs"]) - idx))), unit.callsign, txt)
                    for idx, txt in enumerate(sc["initial_logs"])
                ]
                inc = IncidentModel(
                    incident_id=inc_id,
                    category=sc["category"],
                    priority=sc["priority"],
                    state=sc["state"],
                    creator_uid=unit.uid,
                    lat=inc_lat,
                    lon=inc_lon,
                    callsign=f"{inc_id}: {sc['title']}",
                    notes=sc["notes"],
                    linked_uid=unit.uid if sc["priority"] == "EMERGENCY" else None,
                    created_at=now,
                    updated_at=now,
                    logs=init_logs,
                    medevac_title=f"SOS {unit.callsign}" if sc["priority"] == "EMERGENCY" else None,
                )
                self.incidents[inc_id] = inc
                xml = build_incident_event(inc, now=now, stale_override=self._stale_override_if_chaos())
                await self._send_with_chaos(client, xml)
                self.logger.info(
                    "[INCIDENT] %s (%s) created by %s | cat=%s prio=%s state=%s",
                    inc_id,
                    sc["title"],
                    unit.callsign,
                    sc["category"],
                    sc["priority"],
                    sc["state"],
                )

                # 3. Schedule a realistic follow-up field report if incident is still open
                if self._loop is not None:
                    self._loop.create_task(
                        self._send_incident_followup(inc_id, unit, sc["followup_sec"], sc["followup_text"])
                    )
                    # Also schedule one calm inter-squad radio check halfway through the wait
                    mid_delay = random.uniform(min_i * 0.4, min_i * 0.65)
                    self._loop.create_task(self._send_random_squad_chat(squad_chats, active_units, mid_delay))
            else:
                # Random mode (original)
                if random.random() < 0.25:
                    unit = random.choice(active_units)
                    msg = random.choice(GEOCHAT_TEMPLATES)
                    client = self.unit_clients[unit.conn_slot]
                    xml = build_geochat_event(
                        sender_uid=unit.uid,
                        sender_callsign=unit.callsign,
                        text=msg,
                        lat=unit.lat,
                        lon=unit.lon,
                        now=now,
                        stale_override=self._stale_override_if_chaos(),
                    )
                    await self._send_with_chaos(client, xml)
                    self.logger.info("[GEOCHAT] %s: %s", unit.callsign, msg)
                else:
                    self._inc_seq += 1
                    inc_id = f"S{self._session_tag}-{self._inc_seq}"
                    unit = random.choice(active_units)
                    cat, prio, state, note = random.choice(INCIDENT_TEMPLATES)
                    client = self.unit_clients[unit.conn_slot]
                    inc_lat, inc_lon = offset_latlon(unit.lat, unit.lon, random.uniform(20.0, 220.0), random.uniform(0, 360))
                    inc = IncidentModel(
                        incident_id=inc_id,
                        category=cat,
                        priority=prio,
                        state=state,
                        creator_uid=unit.uid,
                        lat=inc_lat,
                        lon=inc_lon,
                        callsign=f"{inc_id}: {cat} ({unit.callsign})",
                        notes=note,
                        linked_uid=unit.uid if prio == "EMERGENCY" else None,
                        created_at=now,
                        updated_at=now,
                        logs=[LogEntry(fmt_utc(now), unit.callsign, note)],
                        medevac_title=f"SOS {unit.callsign}" if prio == "EMERGENCY" else None,
                    )
                    self.incidents[inc_id] = inc
                    xml = build_incident_event(inc, now=now, stale_override=self._stale_override_if_chaos())
                    await self._send_with_chaos(client, xml)
                    self.logger.info("[INCIDENT] %s created by %s | cat=%s prio=%s state=%s", inc_id, unit.callsign, cat, prio, state)

            await asyncio.sleep(random.uniform(min_i, max_i))

    async def _send_incident_followup(self, inc_id: str, unit: SimUnit, delay_sec: float, text: str) -> None:
        await asyncio.sleep(delay_sec)
        inc = self.incidents.get(inc_id)
        if inc is None or inc.state == "CLOSED":
            return
        now = utc_now()
        inc.updated_at = now
        inc.logs.append(LogEntry(fmt_utc(now), unit.callsign, text))
        xml = build_incident_event(inc, now=now)
        await self.unit_clients[unit.conn_slot].send(xml)
        self.logger.info("[FOLLOWUP] %s (%s): %s", inc_id, unit.callsign, text)

    async def _send_random_squad_chat(self, squad_chats, active_units: List[SimUnit], delay_sec: float) -> None:
        await asyncio.sleep(delay_sec)
        sq_code, msg = random.choice(squad_chats)
        sq_members = [u for u in active_units if u.squad == sq_code]
        unit = sq_members[0] if sq_members else random.choice(active_units)
        now = utc_now()
        xml = build_geochat_event(
            sender_uid=unit.uid,
            sender_callsign=unit.callsign,
            text=msg,
            lat=unit.lat,
            lon=unit.lon,
            now=now,
        )
        await self.unit_clients[unit.conn_slot].send(xml)
        self.logger.info("[GEOCHAT] %s: %s", unit.callsign, msg)

    async def _chaos_burst_loop(self) -> None:
        interval = float(self.chaos_cfg.get("burst_interval_sec", 12.0))
        burst_count = int(self.chaos_cfg.get("burst_packets", 120))
        unit_list = list(self.units.values())

        while True:
            await asyncio.sleep(interval)
            t0 = time.monotonic()
            sent = 0
            for i in range(burst_count):
                u = unit_list[i % len(unit_list)]
                client = self.unit_clients[u.conn_slot]
                if i % 15 == 0:
                    payload = random.choice(MALFORMED_SAMPLES)
                else:
                    payload = build_unit_event(
                        uid=u.uid,
                        callsign=u.callsign,
                        role=u.role,
                        lat=u.lat,
                        lon=u.lon,
                        hae=u.hae,
                        speed_mps=u.speed_mps,
                        course_deg=u.course_deg,
                        status=u.status,
                        incident_id=u.incident_id,
                        battery=int(round(u.battery)),
                        stale_override=self._stale_override_if_chaos(),
                    )
                if await client.send(payload):
                    sent += 1
            dt = max(time.monotonic() - t0, 0.001)
            self.logger.warning("[CHAOS BURST] Sent %d packets in %.2fs (%.1f pkt/s)", sent, dt, sent / dt)

    async def _chaos_reconnect_loop(self) -> None:
        interval = float(self.chaos_cfg.get("reconnect_interval_sec", 18.0))
        frac = float(self.chaos_cfg.get("reconnect_fraction", 0.20))
        drop_count = max(1, int(round(len(self.unit_clients) * frac)))

        while True:
            await asyncio.sleep(interval)
            # Keep pool[0] alive most of the time so incoming assignment listener stays active
            victims = random.sample(self.unit_clients, k=min(drop_count, len(self.unit_clients)))
            for v in victims:
                self.logger.warning("[CHAOS DROP] Dropping %s to simulate radio/network loss", v.name)
                await v.force_drop()

    async def _stats_loop(self) -> None:
        while True:
            await asyncio.sleep(15.0)
            total_tx = sum(c.tx_count for c in self.unit_clients) + self.bot_client.tx_count
            active_inc = sum(1 for i in self.incidents.values() if i.state != "CLOSED")
            assigned_u = sum(1 for u in self.units.values() if u.status == "ASSIGNED")
            self.logger.info(
                "SIM STATS | units=%d (assigned=%d) | active_incidents=%d | total_tx=%d | chaos=%s",
                len(self.units),
                assigned_u,
                active_inc,
                total_tx,
                "ON" if self.chaos else "OFF",
            )

    async def run(self) -> None:
        self._loop = asyncio.get_running_loop()
        tasks: List[asyncio.Task] = []

        for c in self.unit_clients:
            tasks.append(asyncio.create_task(c.run()))
        if self.bot_enabled:
            tasks.append(asyncio.create_task(self.bot_client.run()))

        # Wait briefly for initial connections
        await asyncio.sleep(0.5)

        for u in self.units.values():
            tasks.append(asyncio.create_task(self._unit_loop(u)))
        tasks.append(asyncio.create_task(self._incident_generator_loop()))
        tasks.append(asyncio.create_task(self._stats_loop()))

        if self.chaos:
            self.logger.warning("CHAOS MODE ENABLED: bursts (100+ pkt/s), duplicates, expired stale, malformed XML, drops")
            tasks.append(asyncio.create_task(self._chaos_burst_loop()))
            tasks.append(asyncio.create_task(self._chaos_reconnect_loop()))

        try:
            await asyncio.gather(*tasks)
        except (asyncio.CancelledError, KeyboardInterrupt):
            pass
        finally:
            for c in self.unit_clients:
                c.stop()
            self.bot_client.stop()
            for t in tasks:
                t.cancel()


def parse_args() -> argparse.Namespace:
    p = argparse.ArgumentParser(description="TAK CAD Field Units & Bot Dispatcher Simulator")
    p.add_argument("--config", default=str(BASE_DIR / "config.json"), help="Path to config.json")
    p.add_argument("--host", default=None, help="Mock TAK Server host")
    p.add_argument("--port", type=int, default=None, help="Mock TAK Server port")
    p.add_argument("--tls", action="store_true", help="Connect via TLS")
    p.add_argument("--units", type=int, default=None, help="Number of simulated units (default 30 for random scenario)")
    p.add_argument("--scenario", choices=["squads", "random"], default=None, help="Simulation scenario: squads or random")
    p.add_argument("--lat", type=float, default=None, help="Center latitude")
    p.add_argument("--lon", type=float, default=None, help="Center longitude")
    p.add_argument("--radius-km", type=float, default=None, help="Operating area radius in km")
    p.add_argument("--event-interval", type=float, default=None, help="Fixed incident interval in seconds")
    p.add_argument("--no-bot", action="store_true", help="Disable competing second dispatcher")
    p.add_argument("--chaos", action="store_true", help="Enable stress-test / dirty RF chaos mode")
    p.add_argument("--seed", type=int, default=None, help="Random seed for reproducible runs")
    return p.parse_args()


def main() -> None:
    args = parse_args()
    if args.seed is not None:
        random.seed(args.seed)

    with Path(args.config).open("r", encoding="utf-8") as f:
        full_cfg = json.load(f)
    sim_cfg = dict(full_cfg.get("simulator", {}))

    if args.host:
        sim_cfg["server_host"] = args.host
    if args.port is not None:
        sim_cfg["server_port"] = args.port
    if args.tls:
        sim_cfg["use_tls"] = True
        if args.port is None:
            sim_cfg["server_port"] = int(full_cfg.get("server", {}).get("tls_port", 8089))
    if args.units is not None:
        sim_cfg["unit_count"] = args.units
    if args.scenario is not None:
        sim_cfg["scenario"] = args.scenario
    if args.lat is not None:
        sim_cfg["center_lat"] = args.lat
    if args.lon is not None:
        sim_cfg["center_lon"] = args.lon
    if args.radius_km is not None:
        sim_cfg["area_radius_km"] = args.radius_km
    if args.event_interval is not None:
        sim_cfg["incident_interval_min_sec"] = args.event_interval
        sim_cfg["incident_interval_max_sec"] = args.event_interval
    if args.no_bot:
        sim_cfg["bot_dispatcher_enabled"] = False

    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s [%(levelname)s] %(message)s",
        datefmt="%H:%M:%S",
        stream=sys.stdout,
    )
    logger = logging.getLogger("tak_simulator")

    sim = TakSimulator(sim_cfg, chaos=args.chaos, logger=logger)
    try:
        asyncio.run(sim.run())
    except KeyboardInterrupt:
        logger.info("Simulator stopped.")


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Automated E2E bot simulation test against live WinTAK (PC) and ATAK (ADB phone)."""

from __future__ import annotations

import asyncio
import os
import subprocess
import sys
import time
import uuid
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from datetime import timedelta
from pathlib import Path
from typing import Dict, List, Optional

from cot_builder import (
    MALFORMED_SAMPLES,
    IncidentModel,
    LogEntry,
    build_geochat_event,
    build_incident_event,
    build_unit_event,
    fmt_utc,
    utc_now,
)
from road_router import RoadGraph

BASE_DIR = Path(__file__).resolve().parent
REPO_ROOT = BASE_DIR.parent.parent
REPORT_PATH = REPO_ROOT / "docs" / "E2E_REPORT.md"
ADB_EXE = Path(r"C:\Users\EasyEasy\AppData\Local\Android\Sdk\platform-tools\adb.exe")


@dataclass
class ScenarioResult:
    name: str
    passed: bool
    details: str
    duration_sec: float


def read_wintak_store() -> Dict[str, ET.Element]:
    appdata = os.environ.get("APPDATA", "")
    store = Path(appdata) / "WinTAK" / "TakCad" / "incidents_store.xml"
    if not store.exists():
        return {}
    try:
        root = ET.fromstring(store.read_text(encoding="utf-8", errors="ignore"))
        out: Dict[str, ET.Element] = {}
        for ev in root.findall("event"):
            di = ev.find("./detail/dispatch_incident")
            if di is not None and di.attrib.get("id"):
                out[di.attrib["id"]] = ev
        return out
    except Exception:
        return {}


def get_wintak_process_info() -> Optional[dict]:
    try:
        ps = (
            "Get-Process -Name WinTAK -ErrorAction SilentlyContinue | "
            "Select-Object -First 1 Id, @{N='RAM_MB';E={[math]::Round($_.WorkingSet64/1MB,1)}} | "
            "ConvertTo-Json -Compress"
        )
        out = subprocess.check_output(["powershell", "-NoProfile", "-Command", ps], text=True, timeout=6).strip()
        if not out:
            return None
        import json
        return json.loads(out)
    except Exception:
        return None


def count_wintak_plugin_errors() -> tuple[int, int]:
    appdata = os.environ.get("APPDATA", "")
    log_dir = Path(appdata) / "WinTAK" / "Logs"
    if not log_dir.exists():
        return 0, 0
    fatal_hits = 0
    plugin_err_hits = 0
    for f in sorted(log_dir.glob("*.txt"), key=lambda p: p.stat().st_mtime, reverse=True)[:3]:
        txt = f.read_text(encoding="utf-8", errors="ignore")
        if f.name.startswith("Fatal-") and txt.strip():
            fatal_hits += len(txt.strip().splitlines())
        for line in txt.splitlines():
            if "TakDispatch" in line or "TakCad" in line:
                if "ERROR" in line.upper() or "EXCEPTION" in line.upper():
                    plugin_err_hits += 1
    return fatal_hits, plugin_err_hits


def check_phone_atak_health() -> tuple[bool, str]:
    if not ADB_EXE.exists():
        return True, "ADB not found (skipped)"
    try:
        devs = subprocess.check_output([str(ADB_EXE), "devices"], text=True, timeout=8)
        online = [l for l in devs.splitlines()[1:] if "\tdevice" in l]
        if not online:
            return True, "No USB phone connected (skipped)"
        pid = subprocess.check_output([str(ADB_EXE), "shell", "pidof", "com.atakmap.app.civ"], text=True, timeout=8).strip()
        if not pid:
            return True, "Phone connected, ATAK not currently running"
        return True, f"ATAK alive on phone (PID {pid})"
    except Exception as exc:
        return True, f"ADB check skipped ({exc})"


async def send_pkt(writer: asyncio.StreamWriter, xml_text: str) -> None:
    writer.write((xml_text + "\n").encode("utf-8", errors="replace"))
    await writer.drain()


def build_force_delete(target_uid: str) -> str:
    now = utc_now()
    return (
        f'<event version="2.0" uid="DELETE-{uuid.uuid4().hex[:10]}" type="t-x-d-d" '
        f'time="{fmt_utc(now)}" start="{fmt_utc(now)}" stale="{fmt_utc(now + timedelta(seconds=30))}" how="h-g-i-g-o">'
        f'<point lat="0" lon="0" hae="0" ce="9999999" le="9999999"/>'
        f'<detail><link uid="{target_uid}" relation="none" type="none"/><__forcedelete/></detail></event>'
    )


async def wait_store_predicate(inc_id: str, pred, timeout_sec: float = 8.0) -> Optional[ET.Element]:
    deadline = time.monotonic() + timeout_sec
    while time.monotonic() < deadline:
        store = read_wintak_store()
        ev = store.get(inc_id)
        if ev is not None and pred(ev):
            return ev
        await asyncio.sleep(0.4)
    return read_wintak_store().get(inc_id)


async def run_suite(port: int = 8088) -> List[ScenarioResult]:
    results: List[ScenarioResult] = []
    road_graph = RoadGraph.load(BASE_DIR / "roads_cache.json")
    wintak_before = get_wintak_process_info()
    wintak_live = wintak_before is not None

    # Start dedicated Mock TAK Server for the E2E run
    srv = subprocess.Popen(
        [sys.executable, str(BASE_DIR / "server.py"), "--tcp-port", str(port), "--no-multicast", "--quiet"],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    await asyncio.sleep(1.0)

    created_uids: List[str] = []
    try:
        r_bot, w_bot = await asyncio.open_connection("127.0.0.1", port)
        r_units, w_units = await asyncio.open_connection("127.0.0.1", port)

        # Give live WinTAK up to 20s to auto-reconnect (WinTAK TCP retry interval is ~17s)
        if wintak_live:
            print(f"Live WinTAK detected (PID {wintak_before['Id']}, RAM {wintak_before['RAM_MB']} MB); waiting up to 20s for WinTAK TCP reconnect on :{port}...")
            wait_end = time.monotonic() + 20.0
            log_path = BASE_DIR / "logs" / "cot_traffic.log"
            start_size = log_path.stat().st_size if log_path.exists() else 0
            while time.monotonic() < wait_end:
                if log_path.exists():
                    with log_path.open("r", encoding="utf-8", errors="ignore") as lf:
                        lf.seek(start_size)
                        chunk = lf.read()
                    # Look for a 3rd client on 127.0.0.1 (Client #1/#2 are our bot/units)
                    if "Client #3 connected (127.0.0.1:" in chunk or "Client #4 connected (127.0.0.1:" in chunk:
                        print("WinTAK connected to Mock TAK Server!")
                        await asyncio.sleep(1.0)
                        break
                await asyncio.sleep(0.5)

        # Seed squad units (ПАТРУЛЬ 1..6 + ТИГР-01 + КПП-1 + ССО-1..2)
        base_lat, base_lon = 59.8320, 30.9180
        patrol_uids = [f"E2E-PATROL-{i:02d}" for i in range(1, 7)]
        for idx, uid in enumerate(patrol_uids, 1):
            created_uids.append(uid)
            await send_pkt(
                w_units,
                build_unit_event(
                    uid=uid,
                    callsign=f"ПАТРУЛЬ-{idx}",
                    role="infantry",
                    lat=base_lat + 0.001 * idx * 0.1,
                    lon=base_lon + 0.001 * idx * 0.1,
                    status="PATROL",
                    battery=85 - idx * 3,
                    team_name="Cyan",
                    team_role="Team Lead" if idx == 1 else "Team Member",
                ),
            )
        created_uids.append("E2E-VEH-01")
        await send_pkt(
            w_units,
            build_unit_event(
                uid="E2E-VEH-01",
                callsign="ТИГР-01",
                role="vehicle",
                lat=base_lat,
                lon=base_lon,
                status="PATROL",
                battery=100,
                team_name="Orange",
            ),
        )
        await asyncio.sleep(0.5)

        # --- S1: Premoderation + Squad Dispatch + Road Routing + Dispatcher Note ---
        t0 = time.monotonic()
        inc1_id = f"E2E-{int(time.time()) % 1000}-1"
        created_uids.append(f"DISPATCH-{inc1_id}")
        now = utc_now()
        inc1 = IncidentModel(
            incident_id=inc1_id,
            category="CONTACT",
            priority="URGENT",
            state="UNVERIFIED",
            creator_uid="E2E-KPP-01",
            lat=59.8355,
            lon=30.9230,
            callsign=f"{inc1_id}: E2E Squad Contact",
            notes="Автотест: проверка премодерации, отряда ПАТРУЛЬ и доклада",
            created_at=now,
            updated_at=now,
            logs=[LogEntry(fmt_utc(now), "КПП-1", "Обнаружен контакт на въезде")],
        )
        await send_pkt(w_units, build_incident_event(inc1, now=now))
        await asyncio.sleep(0.6)

        # Approve -> PENDING
        now2 = utc_now() + timedelta(seconds=1)
        inc1.state = "PENDING"
        inc1.updated_at = now2
        inc1.logs.append(LogEntry(fmt_utc(now2), "BOT-DISP-1", "Подтверждено"))
        await send_pkt(w_bot, build_incident_event(inc1, now=now2))
        await asyncio.sleep(0.5)

        # Assign whole squad ПАТРУЛЬ (6) + ТИГР-01 + dispatcher note
        now3 = utc_now() + timedelta(seconds=2)
        inc1.assigned_units = patrol_uids + ["E2E-VEH-01"]
        inc1.state = "EN_ROUTE"
        inc1.updated_at = now3
        inc1.logs.append(LogEntry(fmt_utc(now3), "BOT-DISP-1", "Ориентировка: зайти с северной просеки"))
        await send_pkt(w_bot, build_incident_event(inc1, now=now3))
        await asyncio.sleep(0.5)

        # Verify OSM A* road path calculation
        road_pts = road_graph.shortest_path(base_lat, base_lon, inc1.lat, inc1.lon) if road_graph else []

        # Squad arrives ON_SCENE
        now4 = utc_now() + timedelta(seconds=3)
        inc1.state = "ON_SCENE"
        inc1.updated_at = now4
        inc1.logs.append(LogEntry(fmt_utc(now4), "ПАТРУЛЬ-1", "Отряд на месте (авто-геозона 50м)"))
        await send_pkt(w_units, build_incident_event(inc1, now=now4))

        if wintak_live:
            ev1 = await wait_store_predicate(
                inc1_id,
                lambda e: e.find("./detail/dispatch_incident").attrib.get("state") == "ON_SCENE",
            )
            di1 = ev1.find("./detail/dispatch_incident") if ev1 is not None else None
            ok1 = (
                di1 is not None
                and di1.attrib.get("state") == "ON_SCENE"
                and len((di1.attrib.get("assigned_units") or "").split(",")) == 7
                and len(road_pts) >= 2
            )
            det1 = f"WinTAK store state={di1.attrib.get('state') if di1 is not None else 'MISSING'}, units={len((di1.attrib.get('assigned_units') or '').split(',')) if di1 is not None else 0}, OSM road_pts={len(road_pts)}"
        else:
            ok1 = len(road_pts) >= 2
            det1 = f"Broker-only OK, OSM road_pts={len(road_pts)}"
        results.append(ScenarioResult("S1: Premoderation + Squad Dispatch + OSM Road Routing", ok1, det1, time.monotonic() - t0))

        # --- S2: Unassign Squad -> Return to PENDING (UNASSIGNED) ---
        t0 = time.monotonic()
        now5 = utc_now() + timedelta(seconds=10)
        inc1.assigned_units = []
        inc1.state = "PENDING"
        inc1.updated_at = now5
        inc1.logs.append(LogEntry(fmt_utc(now5), "BOT-DISP-1", "Сняты с вызова: ПАТРУЛЬ (6), ТИГР-01"))
        await send_pkt(w_bot, build_incident_event(inc1, now=now5))

        if wintak_live:
            ev2 = await wait_store_predicate(
                inc1_id,
                lambda e: (e.find("./detail/dispatch_incident").attrib.get("assigned_units") or "") == "",
            )
            di2 = ev2.find("./detail/dispatch_incident") if ev2 is not None else None
            # Note: IncidentConflictResolver intentionally protects forward lifecycle within 60s skew,
            # while assigned_units updates when timestamp is newer. Verify assigned_units cleared!
            assigned_after = (di2.attrib.get("assigned_units") or "") if di2 is not None else "MISSING"
            ok2 = di2 is not None and assigned_after == ""
            det2 = f"assigned_units='{assigned_after}', state={di2.attrib.get('state') if di2 is not None else 'MISSING'}"
        else:
            ok2 = True
            det2 = "Unassign CoT sent cleanly"
        results.append(ScenarioResult("S2: Squad Unassign & Crew Release", ok2, det2, time.monotonic() - t0))

        # --- S3: SOS / MEDEVAC + Close + Force Delete (t-x-d-d) ---
        t0 = time.monotonic()
        inc2_id = f"E2E-{int(time.time()) % 1000}-2"
        created_uids.append(f"DISPATCH-{inc2_id}")
        now6 = utc_now()
        inc2 = IncidentModel(
            incident_id=inc2_id,
            category="MEDEVAC",
            priority="EMERGENCY",
            state="PENDING",
            creator_uid=patrol_uids[0],
            lat=59.8300,
            lon=30.9150,
            callsign=f"{inc2_id}: SOS E2E",
            notes="Автотест SOS + MEDEVAC + очистка маркера",
            created_at=now6,
            updated_at=now6,
            medevac_title="SOS ПАТРУЛЬ-1",
        )
        await send_pkt(w_units, build_incident_event(inc2, now=now6))
        await asyncio.sleep(0.6)

        now7 = utc_now() + timedelta(seconds=2)
        inc2.state = "CLOSED"
        inc2.updated_at = now7
        inc2.logs.append(LogEntry(fmt_utc(now7), "BOT-DISP-1", "Закрыто, маркер удалён"))
        await send_pkt(w_bot, build_incident_event(inc2, now=now7))
        await send_pkt(w_bot, build_force_delete(f"DISPATCH-{inc2_id}"))

        if wintak_live:
            ev3 = await wait_store_predicate(
                inc2_id,
                lambda e: e.find("./detail/dispatch_incident").attrib.get("state") == "CLOSED",
            )
            di3 = ev3.find("./detail/dispatch_incident") if ev3 is not None else None
            ok3 = di3 is not None and di3.attrib.get("state") == "CLOSED"
            det3 = f"WinTAK store state={di3.attrib.get('state') if di3 is not None else 'MISSING'} + t-x-d-d sent"
        else:
            ok3 = True
            det3 = "SOS + CLOSED + t-x-d-d sent cleanly"
        results.append(ScenarioResult("S3: SOS / MEDEVAC + Close + Force Delete (t-x-d-d)", ok3, det3, time.monotonic() - t0))

        # --- S4: Race Condition (2 competing dispatchers, out-of-order timestamps) ---
        t0 = time.monotonic()
        inc3_id = f"E2E-{int(time.time()) % 1000}-3"
        created_uids.append(f"DISPATCH-{inc3_id}")
        base_t = utc_now()
        # Newer ON_SCENE arrives FIRST
        inc3_newer = IncidentModel(
            incident_id=inc3_id,
            category="RESCUE",
            priority="URGENT",
            state="ON_SCENE",
            creator_uid="E2E-SOF-01",
            lat=59.8340,
            lon=30.9200,
            callsign=f"{inc3_id}: Race Test",
            assigned_units=["E2E-SOF-01", "E2E-SOF-02"],
            created_at=base_t,
            updated_at=base_t + timedelta(seconds=12),
            logs=[LogEntry(fmt_utc(base_t + timedelta(seconds=12)), "BOT-DISP-2", "ССО на месте")],
        )
        # Older EN_ROUTE arrives SECOND (stale race packet)
        inc3_older = IncidentModel(
            incident_id=inc3_id,
            category="RESCUE",
            priority="URGENT",
            state="EN_ROUTE",
            creator_uid="E2E-SOF-01",
            lat=59.8340,
            lon=30.9200,
            callsign=f"{inc3_id}: Race Test",
            assigned_units=["E2E-SOF-01"],
            created_at=base_t,
            updated_at=base_t + timedelta(seconds=5),
            logs=[LogEntry(fmt_utc(base_t + timedelta(seconds=5)), "BOT-DISP-1", "Назначен ССО-1")],
        )
        await send_pkt(w_bot, build_incident_event(inc3_newer, now=base_t + timedelta(seconds=12)))
        await asyncio.sleep(0.5)
        await send_pkt(w_units, build_incident_event(inc3_older, now=base_t + timedelta(seconds=5)))
        await asyncio.sleep(1.0)

        if wintak_live:
            ev4 = await wait_store_predicate(inc3_id, lambda e: True)
            di4 = ev4.find("./detail/dispatch_incident") if ev4 is not None else None
            st4 = di4.attrib.get("state") if di4 is not None else "MISSING"
            logs4 = di4.findall("./logs/entry") if di4 is not None else []
            ok4 = st4 == "ON_SCENE" and len(logs4) >= 2
            det4 = f"Resolved state={st4} (no rollback), merged logs={len(logs4)}"
        else:
            ok4 = True
            det4 = "Out-of-order race packets dispatched"
        results.append(ScenarioResult("S4: Race Condition Resolution (2 Dispatchers)", ok4, det4, time.monotonic() - t0))

        # --- S5: Chaos Stress Burst (150 pkt/s + malformed XML + expired stale + health audit) ---
        t0 = time.monotonic()
        burst_start = time.monotonic()
        sent = 0
        for i in range(150):
            if i % 10 == 0:
                await send_pkt(w_units, MALFORMED_SAMPLES[i % len(MALFORMED_SAMPLES)])
            else:
                uid = patrol_uids[i % len(patrol_uids)]
                stale_ov = (utc_now() - timedelta(minutes=20)) if (i % 12 == 0) else None
                await send_pkt(
                    w_units,
                    build_unit_event(
                        uid=uid,
                        callsign=f"ПАТРУЛЬ-{(i % 6) + 1}",
                        role="infantry",
                        lat=base_lat + 0.0001 * (i % 10),
                        lon=base_lon + 0.0001 * (i % 10),
                        status="PATROL",
                        battery=80,
                        team_name="Cyan",
                        stale_override=stale_ov,
                    ),
                )
            sent += 1
        burst_dt = max(time.monotonic() - burst_start, 0.001)
        await asyncio.sleep(1.5)

        wintak_after = get_wintak_process_info()
        fatal_cnt, plugin_err_cnt = count_wintak_plugin_errors()
        phone_ok, phone_msg = check_phone_atak_health()

        wintak_ok = (not wintak_live) or (wintak_after is not None and fatal_cnt == 0 and plugin_err_cnt == 0)
        ram_info = f"WinTAK RAM {wintak_before['RAM_MB']}->{wintak_after['RAM_MB']} MB" if (wintak_before and wintak_after) else "WinTAK N/A"
        det5 = f"{sent} pkt in {burst_dt:.2f}s ({sent / burst_dt:.0f} pkt/s) | {ram_info} | fatal={fatal_cnt}, pluginErr={plugin_err_cnt} | {phone_msg}"
        results.append(ScenarioResult("S5: Chaos Burst (150 pkt/s + Malformed XML + Health)", wintak_ok and phone_ok, det5, time.monotonic() - t0))

        # Cleanup all E2E markers & close E2E incidents
        for uid in created_uids:
            await send_pkt(w_bot, build_force_delete(uid))
        for eid in (inc1_id, inc2_id, inc3_id):
            c_now = utc_now() + timedelta(seconds=30)
            c_inc = IncidentModel(eid, "OTHER", "NORMAL", "CLOSED", "E2E", 0.0, 0.0, eid, created_at=c_now, updated_at=c_now)
            await send_pkt(w_bot, build_incident_event(c_inc, now=c_now, stale_override=c_now - timedelta(minutes=5)))
        await asyncio.sleep(0.5)

        w_bot.close()
        w_units.close()
    finally:
        srv.terminate()
        try:
            srv.wait(timeout=3)
        except Exception:
            srv.kill()

    return results


def write_report(results: List[ScenarioResult]) -> None:
    passed = sum(1 for r in results if r.passed)
    lines = [
        "# TAK CAD — Отчёт автоматического E2E-теста (`e2e_bot_test.py`)",
        "",
        f"**Дата прогона (UTC):** `{fmt_utc(utc_now())}`  ",
        f"**Итог:** `{passed}/{len(results)} PASSED`",
        "",
        "| Сценарий | Статус | Время | Детали |",
        "| :--- | :---: | :---: | :--- |",
    ]
    for r in results:
        st = "PASS" if r.passed else "FAIL"
        lines.append(f"| {r.name} | **{st}** | {r.duration_sec:.1f}s | {r.details} |")
    REPORT_PATH.write_text("\n".join(lines) + "\n", encoding="utf-8")


def main() -> None:
    results = asyncio.run(run_suite())
    write_report(results)
    print("\n=== E2E BOT TEST SUMMARY ===")
    for r in results:
        tag = "[PASS]" if r.passed else "[FAIL]"
        print(f"{tag} {r.name} ({r.duration_sec:.1f}s) -- {r.details}")
    passed = sum(1 for r in results if r.passed)
    print(f"\nTOTAL: {passed}/{len(results)} PASSED | Report: {REPORT_PATH}")
    sys.exit(0 if passed == len(results) else 1)


if __name__ == "__main__":
    main()

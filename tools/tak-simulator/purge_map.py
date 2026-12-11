#!/usr/bin/env python3
"""Send TAK Force-Delete (t-x-d-d) and CLOSED CoT events for all previous simulator markers & incidents."""

from __future__ import annotations

import json
import os
import re
import socket
import sys
import time
import uuid
from datetime import datetime, timedelta, timezone
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent


def fmt_utc(dt: datetime) -> str:
    return dt.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def collect_old_uids() -> tuple[list[str], list[str]]:
    uids = {f"SIM-UNIT-{i:02d}" for i in range(1, 51)}
    inc_ids: set[str] = set()

    appdata = os.environ.get("APPDATA")
    if appdata:
        store = Path(appdata) / "WinTAK" / "TakCad" / "incidents_store.xml"
        if store.exists():
            txt = store.read_text(encoding="utf-8", errors="ignore")
            for m in re.findall(r'uid="(DISPATCH-[^"]+)"', txt):
                uids.add(m)
                inc_ids.add(m.replace("DISPATCH-", "", 1))
            try:
                store.unlink()
                print(f"Removed {store}")
            except OSError as exc:
                print(f"Could not remove {store}: {exc}")

    log = BASE_DIR / "logs" / "cot_traffic.log"
    if log.exists():
        txt = log.read_text(encoding="utf-8", errors="ignore")
        for m in re.findall(r"uid=(DISPATCH-[A-Za-z0-9_-]+)", txt):
            uids.add(m)
            inc_ids.add(m.replace("DISPATCH-", "", 1))
        for m in re.findall(r"uid=(SIM-[A-Za-z0-9_-]+)", txt):
            uids.add(m)

    return sorted(uids), sorted(inc_ids)


def send_purge(host: str = "127.0.0.1", port: int = 8088) -> None:
    uids, inc_ids = collect_old_uids()
    now = datetime.now(timezone.utc)
    past = now - timedelta(minutes=10)
    stale_del = now + timedelta(seconds=30)

    packets: list[str] = []

    # 1. Close all old dispatch incidents so WinTAK / ATAK UI drops them from active lists
    for inc_id in inc_ids:
        uid = f"DISPATCH-{inc_id}"
        packets.append(
            f'<event version="2.0" uid="{uid}" type="b-m-p-s-p-loc" '
            f'time="{fmt_utc(now)}" start="{fmt_utc(now)}" stale="{fmt_utc(past)}" how="h-g-i-g-o">'
            f'<point lat="0" lon="0" hae="0" ce="9999999" le="9999999"/>'
            f'<detail><contact callsign="{inc_id}"/>'
            f'<dispatch_incident id="{inc_id}" category="OTHER" priority="NORMAL" state="CLOSED" '
            f'creator_uid="PURGE" created_at="{fmt_utc(past)}" updated_at="{fmt_utc(now)}"/>'
            f"</detail></event>"
        )

    # 2. TAK standard Force Delete (t-x-d-d) for every map marker & old unit UID
    for target_uid in uids:
        packets.append(
            f'<event version="2.0" uid="DELETE-{uuid.uuid4().hex[:12]}" type="t-x-d-d" '
            f'time="{fmt_utc(now)}" start="{fmt_utc(now)}" stale="{fmt_utc(stale_del)}" how="h-g-i-g-o">'
            f'<point lat="0" lon="0" hae="0" ce="9999999" le="9999999"/>'
            f'<detail><link uid="{target_uid}" relation="none" type="none"/>'
            f"<__forcedelete/></detail></event>"
        )

    with socket.create_connection((host, port), timeout=5.0) as sock:
        for pkt in packets:
            sock.sendall((pkt + "\n").encode("utf-8"))
        time.sleep(0.3)

    print(f"Purged {len(uids)} markers and closed {len(inc_ids)} incidents via {host}:{port}")


if __name__ == "__main__":
    send_purge()

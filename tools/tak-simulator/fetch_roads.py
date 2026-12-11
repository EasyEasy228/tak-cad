#!/usr/bin/env python3
"""Fetch real OpenStreetMap road graph around the simulation center into roads_cache.json."""

from __future__ import annotations

import argparse
import json
import math
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
VALID_HIGHWAYS = {
    "primary", "secondary", "tertiary", "unclassified",
    "residential", "service", "track", "path", "living_street", "road",
}


def fetch_via_osm_map_api(lat: float, lon: float, radius_m: int) -> tuple[dict, list]:
    dlat = radius_m / 111320.0
    dlon = radius_m / (111320.0 * max(0.1, math.cos(math.radians(lat))))
    west, south, east, north = lon - dlon, lat - dlat, lon + dlon, lat + dlat
    url = f"https://api.openstreetmap.org/api/0.6/map?bbox={west:.5f},{south:.5f},{east:.5f},{north:.5f}"
    req = urllib.request.Request(url, headers={"User-Agent": "TAK-CAD-Simulator/1.0"})
    with urllib.request.urlopen(req, timeout=25) as resp:
        xml_bytes = resp.read()
    root = ET.fromstring(xml_bytes)

    nodes_raw = {}
    ways_raw = []
    for el in root:
        if el.tag == "node":
            nodes_raw[int(el.attrib["id"])] = (float(el.attrib["lat"]), float(el.attrib["lon"]))
        elif el.tag == "way":
            hw = None
            nds = []
            for ch in el:
                if ch.tag == "nd":
                    nds.append(int(ch.attrib["ref"]))
                elif ch.tag == "tag" and ch.attrib.get("k") == "highway":
                    hw = ch.attrib.get("v")
            if hw in VALID_HIGHWAYS and len(nds) >= 2:
                ways_raw.append(nds)
    print(f"Fetched OSM map XML ({len(nodes_raw)} total nodes, {len(ways_raw)} road ways)")
    return nodes_raw, ways_raw


def fetch_via_overpass_bbox(lat: float, lon: float, radius_m: int) -> tuple[dict, list]:
    dlat = radius_m / 111320.0
    dlon = radius_m / (111320.0 * max(0.1, math.cos(math.radians(lat))))
    bbox = f"{lat - dlat:.5f},{lon - dlon:.5f},{lat + dlat:.5f},{lon + dlon:.5f}"
    query = f"[out:json][timeout:25];(way[\"highway\"]({bbox}););(._;>;);out body;"
    data = urllib.parse.urlencode({"data": query}).encode("utf-8")
    for url in (
        "https://overpass.private.coffee/api/interpreter",
        "https://overpass-api.de/api/interpreter",
    ):
        try:
            req = urllib.request.Request(url, data=data, headers={"User-Agent": "TAK-CAD-Simulator/1.0"})
            with urllib.request.urlopen(req, timeout=25) as resp:
                raw = json.loads(resp.read().decode("utf-8"))
            nodes_raw = {}
            ways_raw = []
            for el in raw.get("elements", []):
                if el.get("type") == "node":
                    nodes_raw[el["id"]] = (float(el["lat"]), float(el["lon"]))
                elif el.get("type") == "way":
                    hw = (el.get("tags") or {}).get("highway")
                    if hw in VALID_HIGHWAYS:
                        ways_raw.append(el.get("nodes", []))
            print(f"Fetched Overpass bbox from {url} ({len(ways_raw)} road ways)")
            return nodes_raw, ways_raw
        except Exception as exc:
            print(f"Overpass {url} failed: {exc}")
    raise RuntimeError("All OSM/Overpass endpoints failed")


def build_graph(lat: float, lon: float, radius_m: int) -> dict:
    try:
        nodes_raw, ways_raw = fetch_via_osm_map_api(lat, lon, radius_m)
    except Exception as exc:
        print(f"OSM map API failed ({exc}), trying Overpass bbox...")
        nodes_raw, ways_raw = fetch_via_overpass_bbox(lat, lon, radius_m)

    adj: dict[int, list[int]] = {}
    used_nodes: dict[int, tuple[float, float]] = {}

    for nds in ways_raw:
        for i in range(len(nds) - 1):
            a, b = nds[i], nds[i + 1]
            if a not in nodes_raw or b not in nodes_raw or a == b:
                continue
            used_nodes[a] = nodes_raw[a]
            used_nodes[b] = nodes_raw[b]
            adj.setdefault(a, [])
            adj.setdefault(b, [])
            if b not in adj[a]:
                adj[a].append(b)
            if a not in adj[b]:
                adj[b].append(a)

    # Keep the largest connected component
    visited = set()
    best_comp: set[int] = set()
    for nid in used_nodes:
        if nid in visited:
            continue
        comp = set()
        stack = [nid]
        visited.add(nid)
        while stack:
            cur = stack.pop()
            comp.add(cur)
            for nxt in adj.get(cur, ()):
                if nxt not in visited:
                    visited.add(nxt)
                    stack.append(nxt)
        if len(comp) > len(best_comp):
            best_comp = comp

    sorted_ids = sorted(best_comp)
    id_map = {old_id: idx for idx, old_id in enumerate(sorted_ids)}
    compact_nodes = [[round(used_nodes[oid][0], 6), round(used_nodes[oid][1], 6)] for oid in sorted_ids]
    compact_adj = [[id_map[nxt] for nxt in adj.get(oid, ()) if nxt in id_map] for oid in sorted_ids]

    return {
        "center_lat": lat,
        "center_lon": lon,
        "radius_m": radius_m,
        "node_count": len(compact_nodes),
        "edge_count": sum(len(nbs) for nbs in compact_adj) // 2,
        "nodes": compact_nodes,
        "adj": compact_adj,
    }


def main() -> None:
    p = argparse.ArgumentParser(description="Fetch OSM road graph for TAK CAD simulator")
    p.add_argument("--config", default=str(BASE_DIR / "config.json"))
    p.add_argument("--radius-m", type=int, default=2200)
    p.add_argument("--out", default=str(BASE_DIR / "roads_cache.json"))
    args = p.parse_args()

    cfg = json.loads(Path(args.config).read_text(encoding="utf-8")).get("simulator", {})
    lat = float(cfg.get("center_lat", 59.8320))
    lon = float(cfg.get("center_lon", 30.9180))

    graph = build_graph(lat, lon, args.radius_m)
    out_path = Path(args.out)
    out_path.write_text(json.dumps(graph), encoding="utf-8")
    print(f"Saved {out_path}: {graph['node_count']} nodes, {graph['edge_count']} road segments")


if __name__ == "__main__":
    main()

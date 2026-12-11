"""Lightweight A* road-network router over locally cached OpenStreetMap roads_cache.json."""

from __future__ import annotations

import heapq
import json
import math
import random
from pathlib import Path
from typing import List, Optional, Tuple

EARTH_RADIUS_M = 6371000.0


def _haversine_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp = math.radians(lat2 - lat1)
    dl = math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * EARTH_RADIUS_M * math.asin(min(1.0, math.sqrt(a)))


class RoadGraph:
    def __init__(self, nodes: List[Tuple[float, float]], adj: List[List[int]]) -> None:
        self.nodes = nodes
        self.adj = adj
        # Precompute edge weights for fast A*
        self.weighted_adj: List[List[Tuple[int, float]]] = []
        for idx, nbs in enumerate(adj):
            lat1, lon1 = nodes[idx]
            w_list = []
            for nb in nbs:
                lat2, lon2 = nodes[nb]
                w_list.append((nb, _haversine_m(lat1, lon1, lat2, lon2)))
            self.weighted_adj.append(w_list)

    @classmethod
    def load(cls, path: Path) -> Optional["RoadGraph"]:
        if not path.exists():
            return None
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            raw_nodes = data.get("nodes", [])
            raw_adj = data.get("adj", [])
            if not raw_nodes or len(raw_nodes) != len(raw_adj):
                return None
            nodes = [(float(p[0]), float(p[1])) for p in raw_nodes]
            return cls(nodes, raw_adj)
        except Exception:
            return None

    def nearest_node(self, lat: float, lon: float) -> int:
        best_idx = 0
        best_d = float("inf")
        for idx, (nlat, nlon) in enumerate(self.nodes):
            # Fast squared Euclidean proxy on small area
            d = (nlat - lat) ** 2 + ((nlon - lon) * 0.5) ** 2
            if d < best_d:
                best_d = d
                best_idx = idx
        return best_idx

    def snap_to_road(self, lat: float, lon: float) -> Tuple[float, float]:
        return self.nodes[self.nearest_node(lat, lon)]

    def shortest_path(self, lat1: float, lon1: float, lat2: float, lon2: float) -> List[Tuple[float, float]]:
        start = self.nearest_node(lat1, lon1)
        goal = self.nearest_node(lat2, lon2)
        if start == goal:
            return [self.nodes[goal]]

        glat, glon = self.nodes[goal]
        open_heap: List[Tuple[float, int]] = [(0.0, start)]
        came_from: dict[int, int] = {}
        g_score: dict[int, float] = {start: 0.0}

        while open_heap:
            _, cur = heapq.heappop(open_heap)
            if cur == goal:
                path_ids = [cur]
                while cur in came_from:
                    cur = came_from[cur]
                    path_ids.append(cur)
                path_ids.reverse()
                return [self.nodes[i] for i in path_ids]

            cur_g = g_score[cur]
            for nb, weight in self.weighted_adj[cur]:
                tentative = cur_g + weight
                if tentative < g_score.get(nb, float("inf")):
                    came_from[nb] = cur
                    g_score[nb] = tentative
                    nlat, nlon = self.nodes[nb]
                    f = tentative + _haversine_m(nlat, nlon, glat, glon)
                    heapq.heappush(open_heap, (f, nb))

        # Fallback straight line if somehow disconnected
        return [self.nodes[start], self.nodes[goal]]

    def build_patrol_route(self, anchor_lat: float, anchor_lon: float, radius_m: float = 700.0) -> List[Tuple[float, float]]:
        """Build a realistic out-and-back or loop patrol route along real roads near anchor."""
        start_id = self.nearest_node(anchor_lat, anchor_lon)
        slat, slon = self.nodes[start_id]

        # Collect candidate nodes within [0.35*R, 1.15*R] of start
        candidates = []
        for idx, (nlat, nlon) in enumerate(self.nodes):
            d = _haversine_m(slat, slon, nlat, nlon)
            if radius_m * 0.35 <= d <= radius_m * 1.15:
                candidates.append(idx)

        if len(candidates) < 2:
            # Small local walk along neighbors
            pts = [self.nodes[start_id]]
            cur = start_id
            for _ in range(10):
                nbs = self.adj[cur]
                if not nbs:
                    break
                cur = random.choice(nbs)
                pts.append(self.nodes[cur])
            return pts + list(reversed(pts[1:-1]))

        wp1 = self.nodes[random.choice(candidates)]
        wp2 = self.nodes[random.choice(candidates)]

        leg1 = self.shortest_path(slat, slon, wp1[0], wp1[1])
        leg2 = self.shortest_path(wp1[0], wp1[1], wp2[0], wp2[1])
        leg3 = self.shortest_path(wp2[0], wp2[1], slat, slon)

        route = leg1 + leg2[1:] + leg3[1:]
        return route if len(route) >= 2 else [self.nodes[start_id]]

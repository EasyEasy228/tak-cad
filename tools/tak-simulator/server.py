#!/usr/bin/env python3
"""Lightweight asyncio Mock TAK Server (CoT XML broker over TCP / TLS + optional UDP Multicast)."""

from __future__ import annotations

import argparse
import asyncio
import hashlib
import json
import logging
import re
import socket
import ssl
import struct
import sys
import time
from collections import deque
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Deque, Dict, Optional, Set, Tuple

BASE_DIR = Path(__file__).resolve().parent
EVENT_OPEN_RE = re.compile(rb"<event\b")
EVENT_CLOSE_TAG = b"</event>"
ATTR_UID_RE = re.compile(rb'uid=["\']([^"\']+)["\']')
ATTR_TYPE_RE = re.compile(rb'type=["\']([^"\']+)["\']')


from xml.sax.saxutils import quoteattr

def build_tak_pong(ping_uid: str = "takPong") -> bytes:
    now = datetime.now(timezone.utc)
    stale = now + timedelta(seconds=30)
    t_str = now.strftime("%Y-%m-%dT%H:%M:%SZ")
    s_str = stale.strftime("%Y-%m-%dT%H:%M:%SZ")
    uid = ping_uid if ping_uid.endswith("-pong") else f"{ping_uid}-pong"
    return (
        f'<event version="2.0" uid={quoteattr(uid)} type="t-x-c-t-r" '
        f'time="{t_str}" start="{t_str}" stale="{s_str}" how="h-g-i-g-o">'
        f'<point lat="0.0" lon="0.0" hae="0.0" ce="9999999" le="9999999"/>'
        f'<detail/></event>\n'
    ).encode("utf-8")


class CotStreamSplitter:
    """Extracts CoT <event>...</event> frames from a raw TCP byte stream, surviving malformed XML."""

    MAX_BUFFER = 256 * 1024

    def __init__(self) -> None:
        self._buf = bytearray()

    def feed(self, chunk: bytes) -> list[bytes]:
        self._buf.extend(chunk)
        frames: list[bytes] = []

        while True:
            # Handle newline-delimited malformed chaos packets that never have </event>
            close_idx = self._buf.find(EVENT_CLOSE_TAG)
            if close_idx != -1:
                end_pos = close_idx + len(EVENT_CLOSE_TAG)
                raw_frame = bytes(self._buf[:end_pos])
                del self._buf[:end_pos]

                # Trim leading whitespace/xml declaration before <event if present,
                # but preserve malformed frames if they don't start cleanly.
                m = EVENT_OPEN_RE.search(raw_frame)
                if m and m.start() > 0:
                    prefix = raw_frame[: m.start()].strip()
                    if prefix and not prefix.startswith(b"<?xml"):
                        # Prefix itself was a malformed/truncated fragment before a valid <event>
                        frames.append(prefix)
                    frames.append(raw_frame[m.start() :])
                else:
                    stripped = raw_frame.strip()
                    if stripped:
                        frames.append(stripped)
                continue

            # Check if a second <event started before the first one closed (truncated XML in chaos mode)
            matches = list(EVENT_OPEN_RE.finditer(self._buf))
            if len(matches) >= 2:
                second_start = matches[1].start()
                broken = bytes(self._buf[:second_start]).strip()
                del self._buf[:second_start]
                if broken:
                    frames.append(broken)
                continue

            # If buffer has a newline and no <event at all, emit it as a malformed packet (chaos test)
            nl_idx = self._buf.find(b"\n")
            if nl_idx != -1 and not matches:
                line = bytes(self._buf[:nl_idx]).strip()
                del self._buf[: nl_idx + 1]
                if line and not line.startswith(b"<?xml"):
                    frames.append(line)
                continue

            # Prevent unbounded growth on garbage streams
            if len(self._buf) > self.MAX_BUFFER:
                dropped = bytes(self._buf[: self.MAX_BUFFER]).strip()
                del self._buf[: self.MAX_BUFFER]
                if dropped:
                    frames.append(dropped)
            break

        return frames


class ClientSession:
    def __init__(self, client_id: int, reader: asyncio.StreamReader, writer: asyncio.StreamWriter, proto: str) -> None:
        self.client_id = client_id
        self.reader = reader
        self.writer = writer
        self.proto = proto
        peer = writer.get_extra_info("peername")
        self.peer_str = f"{peer[0]}:{peer[1]}" if peer else f"client-{client_id}"
        self.queue: asyncio.Queue[bytes] = asyncio.Queue(maxsize=2048)
        self.closed = False

    def enqueue(self, payload: bytes) -> None:
        if self.closed:
            return
        if self.queue.full():
            try:
                self.queue.get_nowait()
            except asyncio.QueueEmpty:
                pass
        try:
            self.queue.put_nowait(payload)
        except asyncio.QueueFull:
            pass


class MulticastBridgeProtocol(asyncio.DatagramProtocol):
    def __init__(self, broker: "MockTakBroker") -> None:
        self.broker = broker
        self.transport: Optional[asyncio.DatagramTransport] = None

    def connection_made(self, transport: asyncio.BaseTransport) -> None:
        self.transport = transport  # type: ignore[assignment]

    def datagram_received(self, data: bytes, addr: Tuple[str, int]) -> None:
        payload = data.strip()
        if not payload:
            return
        self.broker.on_multicast_received(payload, addr)


class MockTakBroker:
    def __init__(self, cfg: dict, logger: logging.Logger, quiet: bool = False) -> None:
        self.cfg = cfg
        self.logger = logger
        self.quiet = quiet
        self.clients: Dict[int, ClientSession] = {}
        self.state_cache: Dict[str, bytes] = {}
        self._next_client_id = 1
        self._mcast_sock: Optional[socket.socket] = None
        self._mcast_transport: Optional[asyncio.DatagramTransport] = None
        self._recent_mcast_hashes: Deque[bytes] = deque(maxlen=512)
        self._recent_mcast_set: Set[bytes] = set()

        # Stats
        self.total_rx = 0
        self.total_tx = 0
        self.interval_rx = 0
        self.interval_tx = 0
        self.preview_chars = int(cfg.get("log_xml_preview_chars", 160))

    def _remember_mcast_tx(self, payload: bytes) -> None:
        digest = hashlib.blake2b(payload, digest_size=12).digest()
        if len(self._recent_mcast_hashes) == self._recent_mcast_hashes.maxlen:
            old = self._recent_mcast_hashes.popleft()
            self._recent_mcast_set.discard(old)
        self._recent_mcast_hashes.append(digest)
        self._recent_mcast_set.add(digest)

    def _is_own_mcast_echo(self, payload: bytes) -> bool:
        digest = hashlib.blake2b(payload, digest_size=12).digest()
        return digest in self._recent_mcast_set

    def _extract_summary(self, payload: bytes) -> str:
        uid_m = ATTR_UID_RE.search(payload)
        type_m = ATTR_TYPE_RE.search(payload)
        uid = uid_m.group(1).decode("utf-8", errors="replace") if uid_m else "?"
        cot_type = type_m.group(1).decode("utf-8", errors="replace") if type_m else "?"
        tag = "CoT"
        if b"<dispatch_incident" in payload:
            tag = "INCIDENT"
        elif b"<dispatch_unit" in payload:
            tag = "UNIT"
        elif b"<__chat" in payload:
            tag = "GEOCHAT"
        elif b"<__video" in payload:
            tag = "UAS-VIDEO"
        elif not payload.startswith(b"<event") or not payload.endswith(b"</event>"):
            tag = "MALFORMED"
        return f"[{tag}] uid={uid} type={cot_type} ({len(payload)}B)"

    def broadcast(self, payload: bytes, sender_id: Optional[int], source_label: str, from_mcast: bool = False) -> None:
        self.total_rx += 1
        self.interval_rx += 1

        # Cache latest valid incident / unit state for newly connecting clients (ATAK/WinTAK replay)
        if payload.startswith(b"<event") and payload.endswith(b"</event>"):
            if b"<dispatch_incident" in payload or b"<dispatch_unit" in payload:
                uid_m = ATTR_UID_RE.search(payload)
                if uid_m:
                    uid_key = uid_m.group(1).decode("utf-8", errors="replace")
                    self.state_cache[uid_key] = payload
                    if len(self.state_cache) > 500:
                        self.state_cache.pop(next(iter(self.state_cache)))

        wire = payload if payload.endswith(b"\n") else (payload + b"\n")
        recipients = 0
        for cid, session in list(self.clients.items()):
            if cid == sender_id or session.closed:
                continue
            session.enqueue(wire)
            recipients += 1
            self.total_tx += 1
            self.interval_tx += 1

        if not from_mcast and self._mcast_sock is not None:
            group = self.cfg.get("udp_multicast_group", "239.2.3.1")
            port = int(self.cfg.get("udp_multicast_port", 6969))
            try:
                self._remember_mcast_tx(payload)
                self._mcast_sock.sendto(payload, (group, port))
                self.total_tx += 1
                self.interval_tx += 1
            except OSError as exc:
                self.logger.warning("UDP multicast send failed: %s", exc)

        summary = self._extract_summary(payload)
        preview = payload[: self.preview_chars].decode("utf-8", errors="replace").replace("\r", "").replace("\n", " ")
        self.logger.debug("RX %s -> %d clients | %s | %s", source_label, recipients, summary, preview)
        if not self.quiet:
            # Keep console readable during high-rate bursts by logging non-unit or sampled traffic
            if "[UNIT]" not in summary or (self.total_rx % 25 == 0):
                self.logger.info("RX %s -> %d | %s", source_label, recipients, summary)

    def on_multicast_received(self, payload: bytes, addr: Tuple[str, int]) -> None:
        # Ignore binary TAK Protobuf v1 (0xBF header) frames from multicast so XML TCP clients (ATAK libcommoncommo) don't crash on non-UTF-8 bytes
        if not payload.startswith(b"<"):
            return
        if self._is_own_mcast_echo(payload):
            return
        self.broadcast(payload, sender_id=None, source_label=f"MCAST {addr[0]}:{addr[1]}", from_mcast=True)

    async def handle_client(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter, proto: str) -> None:
        cid = self._next_client_id
        self._next_client_id += 1
        session = ClientSession(cid, reader, writer, proto)
        self.clients[cid] = session
        self.logger.info("Client #%d connected (%s) via %s | active=%d", cid, session.peer_str, proto, len(self.clients))

        writer_task = asyncio.create_task(self._writer_loop(session))
        splitter = CotStreamSplitter()
        # Send immediate TAK pong so WinTAK/ATAK marks the server connection green right away
        session.enqueue(build_tak_pong(f"mock-tak-{cid}"))
        # Replay cached incidents and units to newly connected client
        for cached_payload in list(self.state_cache.values()):
            wire = cached_payload if cached_payload.endswith(b"\n") else (cached_payload + b"\n")
            session.enqueue(wire)
        try:
            while True:
                data = await reader.read(8192)
                if not data:
                    break
                for frame in splitter.feed(data):
                    # Respond directly to TAK client keepalive pings (t-x-c-t -> t-x-c-t-r)
                    type_m = ATTR_TYPE_RE.search(frame)
                    if type_m and type_m.group(1) == b"t-x-c-t":
                        uid_m = ATTR_UID_RE.search(frame)
                        p_uid = uid_m.group(1).decode("utf-8", errors="replace") if uid_m else f"ping-{cid}"
                        session.enqueue(build_tak_pong(p_uid))
                        continue
                    self.broadcast(frame, sender_id=cid, source_label=f"#{cid}({session.peer_str})")
        except (asyncio.CancelledError, ConnectionResetError, BrokenPipeError, OSError):
            pass
        finally:
            session.closed = True
            self.clients.pop(cid, None)
            writer_task.cancel()
            try:
                writer.close()
                await writer.wait_closed()
            except Exception:
                pass
            self.logger.info("Client #%d disconnected (%s) | active=%d", cid, session.peer_str, len(self.clients))

    async def _writer_loop(self, session: ClientSession) -> None:
        try:
            while not session.closed:
                data = await session.queue.get()
                session.writer.write(data)
                await session.writer.drain()
        except (asyncio.CancelledError, ConnectionResetError, BrokenPipeError, OSError):
            session.closed = True

    async def setup_multicast(self, loop: asyncio.AbstractEventLoop) -> None:
        if not self.cfg.get("udp_multicast_enabled", True):
            return
        group = self.cfg.get("udp_multicast_group", "239.2.3.1")
        port = int(self.cfg.get("udp_multicast_port", 6969))
        ttl = int(self.cfg.get("udp_multicast_ttl", 1))

        # Dedicated sender socket
        tx_sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
        tx_sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, struct.pack("b", ttl))
        tx_sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_LOOP, 1)
        self._mcast_sock = tx_sock

        # Listener socket to ingest CoT from local WinTAK / ATAK over LAN multicast
        try:
            rx_sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
            rx_sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            rx_sock.bind(("", port))
            mreq = struct.pack("4s4s", socket.inet_aton(group), socket.inet_aton("0.0.0.0"))
            rx_sock.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, mreq)
            transport, _ = await loop.create_datagram_endpoint(
                lambda: MulticastBridgeProtocol(self),
                sock=rx_sock,
            )
            self._mcast_transport = transport  # type: ignore[assignment]
            self.logger.info("UDP Multicast bridge active on %s:%d (TTL=%d)", group, port, ttl)
        except OSError as exc:
            self.logger.warning("UDP Multicast listener unavailable (%s); TX-only multicast enabled", exc)

    async def stats_loop(self) -> None:
        last = time.monotonic()
        while True:
            await asyncio.sleep(10.0)
            now = time.monotonic()
            dt = max(now - last, 0.001)
            rx_rate = self.interval_rx / dt
            tx_rate = self.interval_tx / dt
            self.interval_rx = 0
            self.interval_tx = 0
            last = now
            self.logger.info(
                "STATS | clients=%d | rx=%.1f pkt/s (total %d) | tx=%.1f pkt/s (total %d)",
                len(self.clients),
                rx_rate,
                self.total_rx,
                tx_rate,
                self.total_tx,
            )

    def build_tls_context(self) -> ssl.SSLContext:
        cert_file = (BASE_DIR / self.cfg.get("tls_cert_file", "certs/server.crt")).resolve()
        key_file = (BASE_DIR / self.cfg.get("tls_key_file", "certs/server.key")).resolve()
        ca_file = (BASE_DIR / self.cfg.get("tls_ca_file", "certs/ca.crt")).resolve()
        if not cert_file.exists() or not key_file.exists():
            raise FileNotFoundError(
                f"TLS enabled, but cert/key not found ({cert_file}, {key_file}). Run gen_certs.ps1 first."
            )
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(certfile=str(cert_file), keyfile=str(key_file))
        if ca_file.exists():
            ctx.load_verify_locations(cafile=str(ca_file))
        if self.cfg.get("tls_require_client_cert", False):
            ctx.verify_mode = ssl.CERT_REQUIRED
        else:
            ctx.verify_mode = ssl.CERT_OPTIONAL
        return ctx


def configure_logging(log_file_path: Optional[Path]) -> logging.Logger:
    logger = logging.getLogger("mock_tak_server")
    logger.setLevel(logging.DEBUG)
    logger.handlers.clear()

    fmt = logging.Formatter("%(asctime)s [%(levelname)s] %(message)s", datefmt="%H:%M:%S")
    console = logging.StreamHandler(sys.stdout)
    console.setLevel(logging.INFO)
    console.setFormatter(fmt)
    logger.addHandler(console)

    if log_file_path:
        log_file_path.parent.mkdir(parents=True, exist_ok=True)
        fh = logging.FileHandler(log_file_path, encoding="utf-8")
        fh.setLevel(logging.DEBUG)
        fh.setFormatter(logging.Formatter("%(asctime)s [%(levelname)s] %(message)s"))
        logger.addHandler(fh)
    return logger


async def run_server(args: argparse.Namespace) -> None:
    cfg_path = Path(args.config)
    with cfg_path.open("r", encoding="utf-8") as f:
        full_cfg = json.load(f)
    srv_cfg = dict(full_cfg.get("server", {}))

    if args.host:
        srv_cfg["host"] = args.host
    if args.tcp_port is not None:
        srv_cfg["tcp_port"] = args.tcp_port
    if args.tls_port is not None:
        srv_cfg["tls_port"] = args.tls_port
    if args.tls:
        srv_cfg["enable_tls"] = True
    if args.no_multicast:
        srv_cfg["udp_multicast_enabled"] = False
    if args.log_file is not None:
        srv_cfg["log_file"] = args.log_file

    log_file = (BASE_DIR / srv_cfg["log_file"]).resolve() if srv_cfg.get("log_file") else None
    logger = configure_logging(log_file)
    broker = MockTakBroker(srv_cfg, logger, quiet=args.quiet)

    loop = asyncio.get_running_loop()
    await broker.setup_multicast(loop)

    host = srv_cfg.get("host", "127.0.0.1")
    tcp_port = int(srv_cfg.get("tcp_port", 8087))

    servers = []
    tcp_server = await asyncio.start_server(
        lambda r, w: broker.handle_client(r, w, "TCP"),
        host=host,
        port=tcp_port,
    )
    servers.append(tcp_server)
    logger.info("Mock TAK Server listening on TCP %s:%d", host, tcp_port)

    if srv_cfg.get("enable_tls", False):
        tls_port = int(srv_cfg.get("tls_port", 8089))
        tls_ctx = broker.build_tls_context()
        tls_server = await asyncio.start_server(
            lambda r, w: broker.handle_client(r, w, "TLS"),
            host=host,
            port=tls_port,
            ssl=tls_ctx,
        )
        servers.append(tls_server)
        logger.info("Mock TAK Server listening on TLS %s:%d", host, tls_port)

    if log_file:
        logger.info("Full CoT traffic log: %s", log_file)

    stats_task = asyncio.create_task(broker.stats_loop())
    try:
        await asyncio.gather(*(s.serve_forever() for s in servers))
    except (asyncio.CancelledError, KeyboardInterrupt):
        pass
    finally:
        stats_task.cancel()
        for s in servers:
            s.close()
        if broker._mcast_transport:
            broker._mcast_transport.close()
        if broker._mcast_sock:
            broker._mcast_sock.close()
        logger.info("Mock TAK Server stopped.")


def parse_args() -> argparse.Namespace:
    p = argparse.ArgumentParser(description="Mock TAK Server (CoT XML broker)")
    p.add_argument("--config", default=str(BASE_DIR / "config.json"), help="Path to config.json")
    p.add_argument("--host", default=None, help="Bind host (default from config.json)")
    p.add_argument("--tcp-port", type=int, default=None, help="Plain TCP CoT port (default 8087)")
    p.add_argument("--tls-port", type=int, default=None, help="TLS CoT port (default 8089)")
    p.add_argument("--tls", action="store_true", help="Enable TLS listener")
    p.add_argument("--no-multicast", action="store_true", help="Disable UDP Multicast bridge")
    p.add_argument("--log-file", default=None, help="Override traffic log file path (empty to disable)")
    p.add_argument("--quiet", action="store_true", help="Suppress per-packet console logs (keep stats/connections)")
    return p.parse_args()


def main() -> None:
    args = parse_args()
    try:
        asyncio.run(run_server(args))
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()

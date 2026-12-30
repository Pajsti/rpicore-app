#!/usr/bin/env python3
"""
Fake rpicore server for developing/testing the Android app without a Pi.

Mirrors the REAL server semantics verified in rpicore_fixed/.../webui/module.py:
  * HTTP/1.0, JSON, module errors are HTTP 200 + {"ok": false, "error": ...}
  * cookie auth `rpicore_sess`, sessions only in memory (POST /api/server restart drops them)
  * login: wrong password -> 200 {"ok": false}; 5 fails / 300 s -> 429 {"error": "locked"} for 60 s
  * 401 {"ok": false, "error": "unauthorized"}, 403 {"error": "Nemáš oprávnění: <label>", "perm": ..., "module": ...}
  * roles read / editor / admin / default / custom and rights like in webui/rights.py
  * public: /manifest.webmanifest, /login ; everything else needs a session
  * /api/call blocks `_x`, start/stop/restart/load/unload/configure
  * camera.get_status_info leaks `stream_token` (like the real one)

Optional features NOT in the real server (proposed changes), enabled by flags:
  --with-s1   GET /api/events/stream   (SSE, ids, Last-Event-ID resume)      [S-1]
  --with-s2   GET /api/media/cover     (returns a tiny PNG)                  [S-2]
  --with-s3   status.media gets album/file/songid/repeat/random/active_output [S-3]

Usage:  python3 fake_rpicore.py [--port 8888] [--password rpicore]
                                [--mode login_only|acl] [--role read|editor|admin|default] [--perms a,b:camera,c]
                                [--with-s1] [--with-s2] [--with-s3]
Test hooks (NOT in the real server, only under /__fake/*):
  POST /__fake/emit   {"event": "camera.motion", "data": {...}}   -> push to S-1 stream
  POST /__fake/state  {"media_state": "pause", "volume": 30, ...}
"""
from __future__ import annotations

import argparse
import base64
import json
import math
import queue
import secrets
import socket
import struct
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

# Rights and roles like in the server's webui/rights.py. read, config and modules may be for one module: "read:camera".
ALL_PERMS = ["read", "config", "modules", "view_stream", "talk", "recording", "snapshot", "motion", "files_view",
             "files", "feeder", "cast", "logs", "system", "console", "admin"]
PART_OF = {"read": ("config", "modules"), "files_view": ("files",), "logs": ("console",), "system": ("console",)}
ROLES = {"read": ["read", "view_stream", "files_view"],
         "editor": ["read", "config", "view_stream", "files_view", "logs"], "admin": ALL_PERMS, "default": []}
def climate_at(t):
    """Made-up weather: days, a slower wave and a bit of noise."""
    day = math.sin(t / 86400 * 2 * math.pi - 2)
    return (round(21 + 1.5 * day + 2 * math.sin(t / 900000) + .1 * math.sin(t / 700), 2),
            round(50 - 6 * day + 8 * math.sin(t / 700000), 1), round(965 + 12 * math.sin(t / 400000), 1))


def climate_rows(start, end, step):
    """One point per *step*, with half a day without measurements in every tenth day."""
    first = int(start // step + 1) * step
    return [[t, *climate_at(t)] for t in range(first, int(end) + 1, step) if step >= 43200 or t // 43200 % 20]


CALL_PERMS = {module: {m: needs.split() for needs, methods in rights.items() for m in methods.split()}
              for module, rights in {
    "utility": {"read:utility": "get_climate get_climate_history climate_range"},
    "camera": {"view_stream read:camera": "get_mode get_status_info clip_status audio_status",
               "read:camera": "camera_controls speakers", "config:camera": "set_controls apply_controls",
               "talk modules:camera": "speaker_test", "snapshot": "take_snapshot",
               "recording": "start_recording stop_recording is_recording save_clip", "motion": "set_mode toggle_mode"},
    "fishfeeder": {"feeder read:fishfeeder": "get_state get_history get_log next_feed",
                   "feeder config:fishfeeder": "set_schedule set_params", "feeder": "feed_now stop_feeding"},
    "media": {"read:media": "get_volume bt_get_volume playback_status current_song queue_list browse",
              "modules:media": "play pause stop_playback next_track prev_track seek set_volume bt_set_volume set_random "
                               "queue_play update_library"},
    "automation": {"read:automation": "list_rules rule_commands list_switches",
                   "config:automation": "add_rule update_rule toggle_rule remove_rule"},
}.items()}


def allows(have, *needs):
    """Is at least one of *needs* among the rights somebody *has*?"""
    for need in needs:
        right, _, module = need.partition(":")
        if any(r in have or module and f"{r}:{module}" in have for r in (right, *PART_OF.get(right, ()))):
            return True
    return False


def expand(have):
    """*have* with the rights that are a part of them."""
    parts = [part + sep + module for part, wholes in PART_OF.items() for p in have
             for right, sep, module in [p.partition(":")] if right in wholes]
    return list(dict.fromkeys([*have, *parts]))


SPEAKERS = [{"id": "bluez_output.AA_BB_CC_DD_EE_FF.1", "name": "JBL Flip", "kind": "bluetooth", "connected": True},
            {"id": "alsa_output.usb-Fake_DAC-00.analog-stereo", "name": "USB DAC", "kind": "usb", "connected": False}]
# A part of the server's list (server/rpicore/modules/automation/commands.py), enough to try the rule editor.
RULE_COMMANDS = {
    "conditions": [
        {"group": "Čas", "cmd": "time:{7:00}", "name": "V určitý čas", "say": "je %s"},
        {"group": "Čas", "cmd": "between:{22:00-6:00}", "name": "V určité době, třeba v noci (od–do)", "say": "je mezi %s"},
        {"group": "Čas", "cmd": "day:mon-fri", "name": "Je všední den"},
        {"group": "Kamera", "cmd": "event:camera.motion", "name": "Kamera zachytí pohyb"},
        {"group": "Krmítko", "cmd": "event:fishfeeder.started", "name": "Začne krmení"},
    ],
    "actions": [
        {"group": "Kamera", "cmd": "camera:away", "name": "Přepnout kameru na Pryč"},
        {"group": "Kamera", "cmd": "camera:home", "name": "Přepnout kameru na Doma"},
        {"group": "Kamera", "cmd": "camera:clip:{60}", "name": "Uložit klip dlouhý tolik sekund", "say": "uložit klip dlouhý %s s"},
        {"group": "Krmítko", "cmd": "module:fishfeeder:feed_now", "name": "Nakrmit"},
        {"group": "Hudba", "cmd": "module:media:play_radio:Radio Paradise", "name": "Pustit rádio %s", "value": "Radio Paradise"},
    ],
}
BLOCKED = {"start", "stop", "restart", "load", "unload", "configure"}
COOKIE = "rpicore_sess"

# The camera's picture: 160x120, a block moving from left to right in four steps
JPEGS = [base64.b64decode(s) for s in (
    "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDABsSFBcUERsXFhceHBsgKEIrKCUlKFE6PTBCYFVlZF9VXVtqeJmBanGQc1td"
    "hbWGkJ6jq62rZ4C8ybqmx5moq6T/2wBDARweHigjKE4rK06kbl1upKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSk"
    "pKSkpKSkpKSkpKSkpKSkpKSkpKT/wAARCAB4AKADASIAAhEBAxEB/8QAGAABAQEBAQAAAAAAAAAAAAAAAAIFAwT/xAAm"
    "EAEAAAUCBQUBAAAAAAAAAAAAAQIDE1IEkRESNHKxFUFjouFh/8QAGQEBAAMBAQAAAAAAAAAAAAAAAAIDBAUB/8QAHREB"
    "AAMBAQADAQAAAAAAAAAAAAECETEEAxNRIf/aAAwDAQACEQMRAD8AyQFioAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAAAAAAAAAAABVOXnqSyceHNGEOIJGh6X831/T0v5vr+qvup+rfpv+M8aHpfzfX9eGpLyVJpOPHljGHFO"
    "t624jb47V6kBJAAAAAAAAAAAAAdNP1FLvh5c3TT9RS74eXluPa9huAOa6gw9R1FXvj5bjD1HUVe+Plo8/ZZvRyHMBrYw"
    "AAAAAAAAAAAB00/UUu+HlNqphNs6aenPDUU4xkm4c8Pb+ozMYlWP7DaAc50xh6jqKvfHy3GLqKc8dRUjCSbhzx9v60ef"
    "ss3o5DiKtVMJti1Uwm2a9hkxIq1Uwm2LVTCbY2DEirVTCbYtVMJtjYMSKtVMJti1Uwm2NgxIq1Uwm2LVTCbY2DEirVTC"
    "bYtVMJtjYMSKtVMJti1Uwm2NgxpAMjQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA//Z",
    "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDABsSFBcUERsXFhceHBsgKEIrKCUlKFE6PTBCYFVlZF9VXVtqeJmBanGQc1td"
    "hbWGkJ6jq62rZ4C8ybqmx5moq6T/2wBDARweHigjKE4rK06kbl1upKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSk"
    "pKSkpKSkpKSkpKSkpKSkpKSkpKT/wAARCAB4AKADASIAAhEBAxEB/8QAGAABAQEBAQAAAAAAAAAAAAAAAAIFBAP/xAAt"
    "EAEAAAUBBQYHAQAAAAAAAAAAAQIDE1KRBAUREoEVITRDscEUMUFjcaLhIv/EABkBAQADAQEAAAAAAAAAAAAAAAACAwQF"
    "Af/EABkRAQEBAQEBAAAAAAAAAAAAAAABEQIDMv/aAAwDAQACEQMRAD8AyQFioAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAHZs+wXqMtS7y8fpy8Xp2X979f6rvrxLlq2eXdmyM8aHZf3v1/rn2vZfhuT/"
    "AHzc3H6cHs9Oerkrzry75m2OcBNWAAAAAAAAAAAAAA2N3+Dp9fWLoc+7/B0+vrF0Of39V0uPmDP3t5XX2aDP3t5XX2S8"
    "fuI+3xWeA3OeAAAAAAAACrVTCbQtVMJtDY9xIq1Uwm0LVTCbQ2GJFWqmE2haqYTaGwxrbv8AB0+vrF0PDYYRl2SSEYRh"
    "Hv7o/mL3c7v6ro8fMGfvbyuvs0HBvSWaa1yyxj8/lD8J+P3Efb4rOFWqmE2haqYTaN2xgxIq1Uwm0LVTCbQ2GJFWqmE2"
    "haqYTaGwxIq1Uwm0LVTCbQ2GJFWqmE2haqYTaGwxpAMjQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA//9k=",
    "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDABsSFBcUERsXFhceHBsgKEIrKCUlKFE6PTBCYFVlZF9VXVtqeJmBanGQc1td"
    "hbWGkJ6jq62rZ4C8ybqmx5moq6T/2wBDARweHigjKE4rK06kbl1upKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSk"
    "pKSkpKSkpKSkpKSkpKSkpKSkpKT/wAARCAB4AKADASIAAhEBAxEB/8QAGAABAQEBAQAAAAAAAAAAAAAAAAIFAwT/xAAp"
    "EAEAAAUCBgEEAwAAAAAAAAAAAQIDE1IRkQQFEjRyseEUFWOiMUFh/8QAGQEBAQEBAQEAAAAAAAAAAAAAAAMEBQEC/8QA"
    "HBEBAAMAAwEBAAAAAAAAAAAAAAECEQMxMhNR/9oADAMBAAIRAxEAPwDJAUSAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAB24Wh9RUjJ1dOkNddNXq+1/m/X5fFuStZyZUrx2tGxDPGh9r/ADfr8pqc"
    "u6Kc093XphGOnT8vPrT9e/G/48ICiQAAAAAAAAAAAAAD2cr7ibwj7g1GXyvuJvCPuDUYuf23cHgc+I7er4R9OjnxHb1f"
    "CPpKvcLW6lhgOk5YAAAAKtVMJti1Uwm2Nh7iRVqphNsWqmE2xsGJFWqmE2xaqYTbGwYkVaqYTbFqphNsbBiRVqphNsWq"
    "mE2xsGPVyvuJvCPuDUZnLJJpeImjNLGEOj+4f7BpsXN7buDwOfEdvV8I+nRz4iGvD1IQ/noj6Sr2rbqWGKtVMJti1Uwm"
    "2dLYczEirVTCbYtVMJtjYMSKtVMJti1Uwm2NgxpAMjQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA//Z",
    "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDABsSFBcUERsXFhceHBsgKEIrKCUlKFE6PTBCYFVlZF9VXVtqeJmBanGQc1td"
    "hbWGkJ6jq62rZ4C8ybqmx5moq6T/2wBDARweHigjKE4rK06kbl1upKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSk"
    "pKSkpKSkpKSkpKSkpKSkpKSkpKT/wAARCAB4AKADASIAAhEBAxEB/8QAGQABAQEBAQEAAAAAAAAAAAAAAAIFBAYD/8QA"
    "KBABAAAFAQYHAQAAAAAAAAAAAAIDE1KRAQQFERU0YxIhQYGiseFh/8QAGQEBAAMBAQAAAAAAAAAAAAAAAAIDBAUB/8QA"
    "HxEBAAMAAgIDAQAAAAAAAAAAAAECEQRBEzESMlEi/9oADAMBAAIRAxEAPwDJAWKgAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAGhyvvfH9RtetfadaWt6Z40OV974/pyvvfH9Q81P1Lw3/ABnj"
    "6bRKozopfi8XD14cHzWxOxsK5jJyQAeAAAAAAAAAAAAD0Dz70DNyOmvjdgDK1MfeHWTPb60c7o3h1kz2+tHO6NPrDm3+"
    "0gqlMsiwUplkWEthHEiqUyyLBSmWRYNgxIqlMsiwUplkWDYMSKpTLIsFKZZFg2DEiqUyyLBSmWRYNgxIqlMsiwUplkWD"
    "YMSKpTLIsFKZZFg2DEvQMGlMsiw3mXkdNXG7AGZqY+8Osme31o53Vt0uOLa49dIItdPLz00/mjnpTLIsOhSY+MObeP6l"
    "pAM64AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAB//9k=",
)]
PNG = base64.b64decode(        # 1x1
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==")


class State:
    def __init__(self, args):
        self.args = args
        self.lock = threading.RLock()
        self.sessions: dict[str, float] = {}
        self.fails: dict[str, list[float]] = {}
        self.started = time.time()
        self.media = {"state": "play", "volume": 40, "pos": 0, "elapsed": 12.0,
                      "at": time.time(), "random": 0, "repeat": 0}
        self.queue = [
            {"pos": 0, "file": "Artist/Album/01 One.flac", "title": "One", "artist": "Artist",
             "name": "", "duration": "215.0", "album": "Album"},
            {"pos": 1, "file": "Artist/Album/02 Two.flac", "title": "Two", "artist": "Artist",
             "name": "", "duration": "180.0", "album": "Album"},
        ]
        self.feeder = {"feeding": False, "progress": [0, 0], "feed_started": None, "history": [
            {"ts": "2026-11-30T07:01:00", "source": "plán", "result": "ok", "cycles": 2}]}
        self.camera_mode = "away"
        self.motion_count = 0
        self.fan = False
        self.mytail = {"funnel": False, "lan": True, "exit": True}
        self.zones = []
        self.stamp = {"timestamp": False, "timestamp_live": False}     # saved things, live picture
        self.roles = {}                 # changed roles
        self.devices = {"127.0.0.1": {"role": args.role, "label": "Test"},
                        "192.168.1.50": {"role": "admin", "label": "Admin"}}
        if args.perms is not None:
            self.devices["127.0.0.1"].update(role="custom", perms=[p for p in args.perms.split(",") if p])
        self.default_role = "default"
        self.speaker = ""               # "" = automatic
        self.rules = []
        self.switches = []
        self.voice = {"id": "", "since": 0.0, "bytes": 0, "peak": 0, "pieces": 0}
        self.controls = {"focus_auto": True, "focus": 0, "exposure_auto": True, "exposure": 156,
                         "brightness": 0, "contrast": 128, "power_line": 50}
        self.modules = {n: {"status": "running", "version": "1.0.0", "description": n,
                            "config": {"auto_start": True}}
                        for n in ("utility", "webui", "media", "camera", "fishfeeder", "automation")}
        self.available = sorted(["automation", "camera", "dev", "fishfeeder", "googlecast", "media",
                                 "network", "smarthome", "storage", "tailscale", "tunnel", "utility",
                                 "webui"])
        self.subs: list[queue.Queue] = []
        self.event_id = 1000
        self.ring: list[tuple[int, str, dict]] = []

    # elapsed with interpolation like a real player
    def elapsed(self):
        m = self.media
        if m["state"] == "play":
            return min(215.0, m["elapsed"] + (time.time() - m["at"]))
        return m["elapsed"]

    def emit(self, event, data):
        with self.lock:
            self.event_id += 1
            item = (self.event_id, event, data)
            self.ring.append(item)
            self.ring = self.ring[-200:]
            for q in list(self.subs):
                try:
                    q.put_nowait(item)
                except queue.Full:
                    self.subs.remove(q)

    def role_of(self, ip):
        return self.devices.get(ip, {}).get("role", self.default_role)

    def perms_for(self, ip):
        role = self.role_of(ip)
        if role == "custom":
            return self.devices[ip].get("perms", [])
        return ALL_PERMS[:] if self.args.mode == "login_only" else self.roles.get(role, ROLES[role])

    def acl(self, action, body):
        """POST /api/acl/<action>"""
        role, ip = body.get("role"), body.get("ip")
        if action == "role":
            self.roles.pop(role, None)
            if body.get("perms") is not None:
                self.roles[role] = list(dict.fromkeys([*body["perms"], *(["admin"] if role == "admin" else [])]))
        elif action == "meta":
            self.args.mode = body.get("mode") or self.args.mode
            self.default_role = body.get("default_role") or self.default_role
        elif ip not in self.devices:
            return {"ok": False, "error": "IP not found"}
        elif action in ("set", "delete") and role != "admin" and not any(
                d["role"] == "admin" for k, d in self.devices.items() if k != ip):
            return {"ok": False, "error": "Je to poslední Admin."}
        elif action == "delete":
            del self.devices[ip]
        else:
            self.devices[ip].update({k: v for k, v in body.items() if k in ("role", "perms", "label")})
        return {"ok": True}


def make_handler(st: State):
    class H(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.0"

        def log_message(self, *a):  # quiet
            if st.args.verbose:
                super().log_message(*a)

        # ── helpers ──
        def _cookie(self):
            for part in self.headers.get("Cookie", "").split(";"):
                k, _, v = part.strip().partition("=")
                if k == COOKIE:
                    return v
            return ""

        def _authed(self):
            tok = self._cookie()
            with st.lock:
                exp = st.sessions.get(tok, 0)
                if time.time() < exp:
                    return True
                st.sessions.pop(tok, None)
                return False

        def _send(self, code, ct, body, extra=None):
            try:
                self.send_response(code)
                self.send_header("Content-Type", ct)
                self.send_header("Content-Length", str(len(body)))
                self.send_header("X-Content-Type-Options", "nosniff")
                for k, v in (extra or []):
                    self.send_header(k, v)
                self.end_headers()
                self.wfile.write(body)
            except OSError:
                pass

        def _json(self, data, code=200, extra=None):
            self._send(code, "application/json", json.dumps(data, default=str).encode(), extra)

        def _body(self):
            n = int(self.headers.get("Content-Length", 0) or 0)
            if n > 1_000_000:
                raise ValueError("too large")
            raw = self.rfile.read(n) if n else b""
            if not raw:
                return {}
            d = json.loads(raw)
            if not isinstance(d, dict):
                raise ValueError("expected object")
            return d

        def _perm(self, *needs):
            """One of *needs* is enough."""
            if allows(st.perms_for(self.client_address[0]), *needs):
                return True
            perm, _, module = needs[0].partition(":")
            self._json({"ok": False, "error": f"Nemáš oprávnění: {perm}", "perm": perm,
                        **({"module": module} if module else {})}, 403)
            return False

        # ── GET ──
        def do_GET(self):
            u = urlparse(self.path)
            p, qs = u.path.rstrip("/") or "/", parse_qs(u.query)
            if p == "/manifest.webmanifest":
                return self._send(200, "application/manifest+json", json.dumps(
                    {"name": "rpicore", "short_name": "rpicore", "id": "/rpicore",
                     "start_url": "/rpicore"}).encode(), [("Cache-Control", "public, max-age=86400")])
            if p == "/login":
                return self._send(200, "text/html; charset=utf-8", b"<html>login</html>")
            if not self._authed():
                if p.startswith("/api/") or p in ("/camera-stream", "/camera-snapshot"):
                    return self._json({"ok": False, "error": "unauthorized"}, 401)
                return self._send(302, "text/plain", b"", [("Location", "/login")])
            if p == "/api/status":
                return self._json(self._status())
            if p == "/api/logs":
                if not self._perm("logs"):
                    return
                return self._json({"lines": ["2026-11-30 19:00:00 INFO     rpicore.camera: Motion detected! (diff=900 bytes)"]})
            if p == "/api/logs/stream":
                if not self._perm("logs"):
                    return
                return self._sse(lambda: iter(()), heartbeat_only=True)
            if p.startswith("/api/config/"):
                name = p.rsplit("/", 1)[-1]
                if not self._perm("admin" if name == "webui" else f"read:{name}"):
                    return
                return self._json(self._config(name))
            if p == "/api/files":
                if not self._perm("files_view"):
                    return
                return self._json({"files": [{"name": "snap_20261130_190102.jpg",
                                              "path": "/home/pi/snapshots/snap_20261130_190102.jpg",
                                              "size": 41234, "size_str": "40 KB",
                                              "mtime": time.time(), "ext": ".jpg"}],
                                   "folder": "/home/pi/snapshots", "count": 1, "total_str": "40 KB"})
            if p == "/api/files/download":
                if not self._perm("files_view"):
                    return
                return self._send(200, "image/jpeg", JPEGS[0])
            if p in ("/rpicore/snapshot", "/camera-snapshot"):
                if not self._perm("view_stream"):
                    return
                return self._send(200, "image/jpeg", JPEGS[0], [("Cache-Control", "no-store")])
            if p in ("/rpicore/videostream/mjpeg", "/camera-stream"):
                if not self._perm("view_stream"):
                    return
                return self._mjpeg()
            if p == "/api/wol/devices":
                if not self._perm("read:network"):
                    return
                return self._json({"devices": []})
            if p == "/api/acl":
                if not self._perm("admin"):
                    return
                now = time.strftime("%Y-%m-%dT%H:%M:%S")
                return self._json({
                    "ok": True, "all_perms": ALL_PERMS, "meta": {"mode": st.args.mode, "default_role": st.default_role},
                    "has_admin": any(d["role"] == "admin" for d in st.devices.values()),
                    "entries": [{"ip": ip, "last_seen": now, "count": 1, **d} for ip, d in st.devices.items()],
                    "roles": {r: {"perms": st.roles.get(r, perms), "changed": r in st.roles} for r, perms in ROLES.items()},
                    "scopes": {m: ["read", "modules"] if m in ("dev", "storage", "tailscale", "tunnel")
                               else ["read", "config", "modules"] for m in st.available if m != "webui"}})
            if p == "/api/events/stream" and st.args.with_s1:
                return self._events(qs)
            if p == "/api/media/cover" and st.args.with_s2:
                if not self._perm("read:media"):
                    return
                return self._send(200, "image/png", PNG, [("Cache-Control", "public, max-age=86400")])
            return self._json({"ok": False, "error": "not found"}, 404)

        # ── POST ──
        def do_POST(self):
            p = urlparse(self.path).path.rstrip("/")
            if p.startswith("/__fake/"):
                return self._fake(p)
            if p == "/api/camera/talk":
                return self._talk()
            try:
                body = self._body()
            except ValueError:
                return self._json({"ok": False, "error": "invalid JSON"}, 400)
            ip = self.client_address[0]
            if p == "/api/login":
                now = time.time()
                with st.lock:
                    fails = [t for t in st.fails.get(ip, []) if now - t < 300]
                    st.fails[ip] = fails
                    locked = len(fails) >= 5 and now - fails[-1] < 60
                if locked:
                    return self._json({"ok": False, "error": "locked"}, 429)
                if str(body.get("password", "")) == st.args.password:
                    remember = bool(body.get("remember"))
                    tok = secrets.token_hex(32)
                    with st.lock:
                        st.sessions[tok] = time.time() + (30 * 86400 if remember else 8 * 3600)
                        st.fails.pop(ip, None)
                    age = "Max-Age=2592000; " if remember else ""
                    secure = "Secure; " if self.headers.get("X-Forwarded-Proto") == "https" else ""
                    return self._json({"ok": True}, extra=[(
                        "Set-Cookie", f"{COOKIE}={tok}; {age}{secure}Path=/; HttpOnly; SameSite=Lax")])
                with st.lock:
                    st.fails.setdefault(ip, []).append(now)
                time.sleep(0.5)
                return self._json({"ok": False})          # HTTP 200, no "error"
            if p == "/api/logout":
                with st.lock:
                    st.sessions.pop(self._cookie(), None)
                return self._json({"ok": True}, extra=[(
                    "Set-Cookie", f"{COOKIE}=; Max-Age=0; Path=/; HttpOnly; SameSite=Lax")])
            if not self._authed():
                return self._json({"ok": False, "error": "unauthorized"}, 401)
            if p == "/api/call":
                return self._call(body)
            if p == "/api/module":
                name, act = body.get("module", ""), body.get("action", "")
                if not self._perm(f"modules:{name}"):
                    return
                if name == "webui" and act in ("stop", "disable"):
                    return self._json({"ok": False, "error": "Web UI nejde vypnout z webu (odřízl bys se)."})
                if act in ("start", "restart", "enable"):
                    st.modules.setdefault(name, {"status": "running", "version": "1.0.0",
                                                 "description": name, "config": {"auto_start": False}})
                    st.modules[name]["status"] = "running"
                    st.emit("module.status_changed", {"module": name, "old": "stopped", "new": "running"})
                elif act in ("stop", "disable") and name in st.modules:
                    st.modules[name]["status"] = "stopped"
                    st.emit("module.status_changed", {"module": name, "old": "running", "new": "stopped"})
                elif act not in ("autostart_on", "autostart_off"):
                    return self._json({"ok": False, "error": f"unknown: {act}"})
                return self._json({"ok": True})
            if p == "/api/server":
                if not self._perm("system"):
                    return
                if body.get("action") == "restart":
                    with st.lock:
                        st.sessions.clear()          # real behaviour: sessions are lost
                        st.started = time.time()
                        st.ring.clear()
                        st.event_id = 0
                    return self._json({"ok": True, "message": "Restartuji…"})
                return self._json({"ok": True, "message": "Vypínám…"})
            if p == "/api/camera/mode":
                if not self._perm("motion"):
                    return
                m = body.get("mode")
                if m == "toggle":
                    m = "away" if st.camera_mode == "home" else "home"
                if m not in ("home", "away"):
                    return self._json({"ok": False, "error": f"invalid mode: {m}"})
                st.camera_mode = m
                st.emit("camera.mode_changed", {"mode": m})
                return self._json({"ok": True, "mode": m})
            if p == "/api/camera/snapshot":
                if not self._perm("snapshot"):
                    return
                return self._json({"ok": True, "path": "/home/pi/snapshots/snap_20261130_190102.jpg"})
            if p.startswith("/api/config/"):
                name = p.rsplit("/", 1)[-1]
                stamps = {k: v for k, v in body.items() if name == "camera" and k in st.stamp}
                if (stamps or name == "webui") and not self._perm("admin"):
                    return
                if body.keys() - stamps.keys() and not self._perm(f"config:{name}"):
                    return
                if name == "camera":
                    st.stamp.update(stamps)
                    st.zones = body.get("motion.zones", st.zones)
                    st.speaker = body.get("intercom.device", st.speaker)
                return self._json({"ok": True})
            if p.startswith("/api/acl/"):
                if not self._perm("admin"):
                    return
                with st.lock:
                    return self._json(st.acl(p.rsplit("/", 1)[-1], body))
            if p == "/api/files/delete":
                if not self._perm("files"):
                    return
                path = str(body.get("path", ""))
                ok = path.startswith("/home/pi/") and ".." not in path
                return self._json({"ok": ok} if ok else {"ok": False, "error": "Cesta mimo povolené složky"})
            if p == "/api/shell":
                if not self._perm("console"):
                    return
                return self._json({"ok": True, "stdout": "", "stderr": "", "exit_code": 0})
            if p == "/api/system":
                if not self._perm("system"):
                    return
                return self._json(self._system(body))
            return self._json({"ok": False, "error": "not found"}, 404)

        # ── pieces ──
        def _system(self, body):
            a = body.get("action")
            if a in ("reboot", "poweroff"):
                return {"ok": True, "message": "Restartuji RPi…" if a == "reboot" else "Vypínám RPi…"}
            if a in ("fan", "fan_on", "fan_off"):
                st.fan = {"fan_on": True, "fan_off": False}.get(a, st.fan)
                return {"ok": True, "on": st.fan, "text": "manual on" if st.fan else "auto"}
            if a in ("mytail", "mytail_set"):
                if a == "mytail_set":
                    if body.get("key") not in st.mytail:
                        return {"ok": False, "error": "neznámý přepínač"}
                    st.mytail[body["key"]] = bool(body.get("on"))
                return {"ok": True, **st.mytail, "raw": ""}
            if a in ("usb", "usb_reset"):
                return {"ok": True, "state": "ok", "needs_reboot": False, "text": "USB Audio Device: OK", "fixed": False}
            return {"ok": False, "error": f"unknown: {a}"}

        def _status(self):
            perms = st.perms_for(self.client_address[0])
            out = {
                "modules": st.modules, "available": st.available,
                "stats": {"cpu_percent": 12.5, "cpu_freq_mhz": 1000, "cpu_temp": 52.1,
                          "ram_percent": 41.0, "ram_used_mb": 200, "ram_total_mb": 480,
                          "ram_free_mb": 280, "disk_percent": 33.0, "disk_free_gb": 18.2,
                          "net_sent_mb": 10, "net_recv_mb": 20, "timestamp": time.time()},
                "advice": {"status": "ok", "issues": [], "cpu_temp": 52.1, "cpu_percent": 12.5,
                           "ram_percent": 41.0, "candidates": [], "auto_stop": False},
                "host": {"hostname": "fake-rpi", "time": time.strftime("%Y-%m-%d %H:%M:%S"),
                         "uptime_s": int(time.time() - st.started), "ip": "192.168.1.50"},
                "perms": expand(perms), "role": st.role_of(self.client_address[0]), "is_admin": False,
                "client_ip": self.client_address[0],
            }
            if allows(perms, "feeder", "read:fishfeeder"):
                out["feeder"] = self._feeder_state()
            if st.modules["utility"]["status"] == "running":
                t, h, p = climate_at(time.time())
                out["climate"] = {"model": "BME280", "temperature": t, "humidity": h, "pressure": p, "ts": time.time(), "error": None}
            if allows(perms, "read:media"):
                out["media"] = self._media_state()
            return out

        def _media_state(self):
            m = st.media
            d = {"source": "mpd", "state": m["state"], "title": "One", "artist": "Artist",
                 "radio": False, "elapsed": round(st.elapsed(), 1), "duration": 215.0,
                 "volume": float(m["volume"]), "pos": m["pos"], "qlen": len(st.queue)}
            if st.args.with_s3:
                d.update({"album": "Album", "file": st.queue[m["pos"]]["file"], "songid": m["pos"] + 1,
                          "repeat": m["repeat"], "random": m["random"], "active_output": "bluetooth"})
            return d

        def _feeder_state(self):
            f = st.feeder
            return {"feeding": f["feeding"], "progress": f["progress"], "feed_started": f["feed_started"],
                    "relay_on": f["feeding"], "gpio_backend": "sim", "relay_pin": 17,
                    "relay_active_high": True, "feed_times": ["07:01"], "schedule_enabled": True,
                    "schedule_mode": "daily", "cycle_days": [["07:01"]], "cycle_start": "",
                    "cycle_day": None, "today_times": ["07:01"], "next_feed": "2026-12-01T07:01:00",
                    "last_feed": f["history"][0] if f["history"] else None, "cycles": 2,
                    "pulse_on_ms": 1000, "gap_ms": 15000, "pause_ms": 2000, "duration_s": 36.0,
                    "now": time.strftime("%Y-%m-%d %H:%M:%S")}

        def _config(self, mod):
            if mod == "media":
                return {"volume": st.media["volume"], "mpd": {"port": 6600, "music_dir": "~/Music"},
                        "bluetooth": {"enabled": True, "mac": "AA:BB:CC:DD:EE:FF", "backend": "pipewire",
                                      "volume": 55}, "usb_dac": {"enabled": False},
                        "spotify": {"enabled": False}, "radio_stations": [
                            {"name": "Radio Paradise", "url": "http://stream.radioparadise.com/mp3-128"}]}
            if mod == "camera":
                return {"mode": st.camera_mode, "motion": {"enabled": True, "sensitivity": 25,
                                                           "cooldown": 5, "record": False, "zones": st.zones},
                        "clips": {"pre_seconds": 15, "post_seconds": 15},
                        "audio": {"enabled": False, "gain": 70}, "resolution": [640, 480], "fps": 15,
                        "intercom": {"device": st.speaker}, **st.stamp}
            return {}

        def _call(self, body):
            mod, meth = body.get("module", ""), body.get("method", "")
            args = body.get("args", []) or []
            if not self._perm(*CALL_PERMS.get(mod, {}).get(meth, ("console",))):
                return
            if mod not in st.modules:
                return self._json({"ok": False, "error": f"Modul '{mod}' není načtený"})
            if meth.startswith("_") or meth in BLOCKED:
                return self._json({"ok": False, "error": f"Metoda '{meth}' není dostupná"})
            m = st.media
            try:
                if mod == "utility":
                    r = self._climate_call(meth, args)
                elif mod == "media":
                    r = self._media_call(meth, args)
                elif mod == "fishfeeder":
                    r = self._feeder_call(meth, args)
                elif mod == "camera":
                    r = self._camera_call(meth, args)
                elif mod == "automation":
                    r = self._automation_call(meth, args)
                else:
                    return self._json({"ok": False, "error": f"Metoda '{meth}' není dostupná"})
            except Exception as e:  # noqa
                return self._json({"ok": False, "error": str(e)})
            return self._json({"ok": True, "result": r})

        def _media_call(self, meth, a):
            m = st.media
            if meth in ("play",):
                m["elapsed"], m["at"], m["state"] = st.elapsed(), time.time(), "play"
            elif meth == "pause":     # real: toggle (pause if playing else resume)
                m["elapsed"], m["at"] = st.elapsed(), time.time()
                m["state"] = "pause" if m["state"] == "play" else "play"
            elif meth == "stop_playback":
                m["state"], m["elapsed"] = "stop", 0.0
            elif meth in ("next_track", "prev_track"):
                m["pos"] = (m["pos"] + (1 if meth == "next_track" else -1)) % len(st.queue)
                m["elapsed"], m["at"] = 0.0, time.time()
                st.emit("media.track_changed", {"song": st.queue[m["pos"]]})
            elif meth == "set_volume":
                m["volume"] = max(0, min(100, int(a[0])))
                st.emit("media.volume", {"volume": m["volume"]})
            elif meth == "get_volume":
                return m["volume"]
            elif meth == "bt_get_volume":
                return {"available": True, "volume": 55, "muted": False}
            elif meth == "bt_set_volume":
                time.sleep(0.8)   # real one shells out to pw-dump/wpctl
                return {"available": True, "volume": max(0, min(100, int(a[0]))), "muted": False}
            elif meth == "seek":
                m["elapsed"], m["at"] = float(a[0]), time.time()
            elif meth == "set_random":
                m["random"] = 1 if a[0] else 0
            elif meth == "playback_status":
                return {"state": m["state"], "volume": str(m["volume"]), "song": str(m["pos"]),
                        "songid": str(m["pos"] + 1), "playlistlength": str(len(st.queue)),
                        "elapsed": str(round(st.elapsed(), 3)), "duration": "215.0",
                        "random": str(m["random"]), "repeat": str(m["repeat"])}
            elif meth == "current_song":
                q = st.queue[m["pos"]]
                return {"file": q["file"], "title": q["title"], "artist": q["artist"],
                        "album": q["album"], "duration": q["duration"], "pos": str(m["pos"])}
            elif meth == "queue_list":
                return {"items": st.queue, "current": m["pos"], "state": m["state"]}
            elif meth == "queue_play":
                m["pos"] = int(a[0]) % len(st.queue)
                m["elapsed"], m["at"], m["state"] = 0.0, time.time(), "play"
            elif meth == "browse":
                return [{"directory": "Artist"}]
            elif meth == "update_library":
                pass
            else:
                raise RuntimeError(f"Metoda '{meth}' není dostupná")
            return None

        def _climate_call(self, meth, a):
            now, first = time.time(), st.started - 60 * 86400
            if meth == "climate_range":
                start, end, points = (list(a) + [None] * 3)[:3]
                start, end, points = max(first, start or first), min(now, end or now), points or 300
                step = max(1, math.ceil((end - start) / points / 300)) * 300
                return {"from": round(first), "to": round(now), "step": step, "points": climate_rows(start, end, step)}
            if meth == "get_climate_history":
                return climate_rows(now - 86400, now, 300)
            raise RuntimeError(f"Metoda '{meth}' není dostupná")

        def _feeder_call(self, meth, a):
            f = st.feeder
            if meth == "get_state":
                return self._feeder_state()
            if meth == "feed_now":
                if f["feeding"]:
                    return {"ok": False, "error": "Krmení už běží"}
                f["feeding"], f["progress"], f["feed_started"] = True, [1, 2], time.time()
                st.emit("fishfeeder.started", {"source": "ruční", "duration_s": 36.0})

                def done():
                    time.sleep(st.args.feed_seconds)
                    f.update(feeding=False, progress=[0, 0], feed_started=None)
                    f["history"].insert(0, {"ts": time.strftime("%Y-%m-%dT%H:%M:%S"),
                                            "source": "ruční", "result": "ok", "cycles": 2})
                    st.emit("fishfeeder.fed", {"source": "ruční", "result": "ok"})
                threading.Thread(target=done, daemon=True).start()
                return {"ok": True}
            if meth == "stop_feeding":
                if not f["feeding"]:
                    return {"ok": False, "error": "Krmení neběží"}
                return {"ok": True}
            if meth == "get_history":
                return f["history"][: int(a[0]) if a else 20]
            if meth == "get_log":
                return []
            raise RuntimeError(f"Metoda '{meth}' není dostupná")

        def _automation_call(self, meth, a):
            def texts(v):
                return [str(x).strip() for x in (v if isinstance(v, list) else [v]) if str(x).strip()]

            def one(items):
                return next(x for x in items if x["id"] == a[0])
            if meth == "rule_commands":
                return RULE_COMMANDS
            if meth in ("list_rules", "list_switches"):
                return st.rules if meth == "list_rules" else st.switches
            if meth in ("add_rule", "update_rule"):
                new = meth == "add_rule"
                name, triggers, actions = a[-4:-1] if len(a) > 3 else a
                rule = {"name": name, "triggers": texts(triggers), "actions": texts(actions), "match": a[-1] if len(a) > 3 else "all"}
                if not name or not rule["triggers"] or not rule["actions"]:
                    raise ValueError("Vyplň název, podmínku i akci")
                rule.update(trigger=" & ".join(rule["triggers"]), action=" + ".join(rule["actions"]))
                if new:
                    st.rules.append({"id": secrets.token_hex(4), "enabled": True, "last_fired": 0, "fire_count": 0})
                saved = st.rules[-1] if new else one(st.rules)
                saved.update(rule)
                return saved
            if meth == "add_switch":
                st.switches.append(dict(zip(("name", "pin", "on_single", "on_double", "on_triple", "on_hold", "pull", "hold_time_ms"), a),
                                        id=secrets.token_hex(4), enabled=True))
            elif meth in ("toggle_rule", "toggle_switch"):
                one(st.rules if meth == "toggle_rule" else st.switches)["enabled"] = bool(a[1])
            elif meth in ("remove_rule", "remove_switch"):
                items = st.rules if meth == "remove_rule" else st.switches
                items.remove(one(items))
            else:
                raise RuntimeError(f"Metoda '{meth}' není dostupná")
            return None

        def _camera_call(self, meth, a=()):
            if meth == "camera_controls":
                return {"controls": {"auto_exposure": {"min": 0, "max": 3, "value": 3},
                                     "exposure_time_absolute": {"min": 2, "max": 5000, "value": 156},
                                     "brightness": {"min": -128, "max": 127, "value": 0}},
                        "config": st.controls, "error": None}
            if meth == "set_controls":
                st.controls.update(a[0])
                return {"ok": True, "applied": a[0], "errors": {}}
            if meth == "speakers":
                return {"device": st.speaker, "automatic": SPEAKERS[0]["name"], "speakers": SPEAKERS}
            if meth == "speaker_test":
                time.sleep(1)
                return next((s["name"] for s in SPEAKERS if s["id"] == st.speaker), SPEAKERS[0]["name"])
            if meth == "get_mode":
                return st.camera_mode
            if meth == "get_status_info":
                return {"module": "camera", "status": "running", "mode": st.camera_mode,
                        "is_recording": False, "motion_enabled": True,
                        "motion_count": st.motion_count, "has_frame": True, "frame_age_s": 0.1,
                        "clip": {"active": False, "remaining_s": 0.0, "buffered_s": 15.0},
                        "audio": {"enabled": False, "running": False, "error": "", "listeners": 0,
                                  "gain": 70},
                        "intercom": {"active": False}, "config": self._config("camera"),
                        "timestamp": {"on": st.stamp["timestamp"], "live": st.stamp["timestamp_live"], "supported": None},
                        "stream_token": "FAKE-SECRET-TOKEN"}   # real server leaks this too
            raise RuntimeError(f"Metoda '{meth}' není dostupná")

        def _talk(self):
            """Intercom: a piece of raw 16 kHz 16-bit mono sound. The speaker "connects" for a second."""
            sound = self.rfile.read(min(int(self.headers.get("Content-Length", 0) or 0), 96_000))
            if not self._authed():
                return self._json({"ok": False, "error": "unauthorized"}, 401)
            if not self._perm("talk"):
                return
            q = parse_qs(urlparse(self.path).query)
            v = st.voice
            if v["id"] != q.get("s", [""])[0]:
                v.update(id=q.get("s", [""])[0], since=time.time(), bytes=0, peak=0, pieces=0)
            v["bytes"] += len(sound)
            v["pieces"] += 1
            v["peak"] = max([v["peak"], *(abs(x) for (x,) in struct.iter_unpack("<h", sound[:len(sound) & ~1]))])
            if q.get("end") == ["1"]:
                print(f"TALK {v['bytes'] / 32000:.1f} s in {v['pieces']} pieces, peak {v['peak']}", flush=True)
                return self._json({"ok": True, "ready": False, "ended": True})
            return self._json({"ok": True, "ready": time.time() - v["since"] > 1, "speaker": SPEAKERS[0]["name"]})

        def _mjpeg(self):
            self.send_response(200)
            self.send_header("Content-Type", "multipart/x-mixed-replace; boundary=frame")
            self.send_header("Cache-Control", "no-cache, no-store")
            self.end_headers()
            try:
                for n in range(600):
                    self.wfile.write(b"--frame\r\nContent-Type: image/jpeg\r\n\r\n" + JPEGS[n // 3 % 4] + b"\r\n")
                    self.wfile.flush()
                    time.sleep(0.2)
            except OSError:
                pass

        def _sse_head(self):
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Cache-Control", "no-cache")
            self.send_header("X-Accel-Buffering", "no")
            self.end_headers()

        def _sse(self, _gen, heartbeat_only=False):
            self._sse_head()
            try:
                while True:
                    self.wfile.write(b": ping\n\n")
                    self.wfile.flush()
                    time.sleep(15)
            except (BrokenPipeError, ConnectionResetError, OSError):
                pass

        def _events(self, qs):
            """S-1 (proposed): bridge to the event bus with ids + resume."""
            since = self.headers.get("Last-Event-ID") or (qs.get("since", [None])[0])
            q: queue.Queue = queue.Queue(maxsize=200)
            with st.lock:
                replay = [i for i in st.ring if since is not None and since.isdigit()
                          and i[0] > int(since)]
                st.subs.append(q)
            self._sse_head()
            try:
                self.wfile.write(b"retry: 5000\n\n")
                for eid, ev, data in replay:
                    self._write_event(eid, ev, data)
                last_ping = time.time()
                while True:
                    try:
                        eid, ev, data = q.get(timeout=1)
                        self._write_event(eid, ev, data)
                    except queue.Empty:
                        if time.time() - last_ping > 15:
                            self.wfile.write(b": ping\n\n")
                            self.wfile.flush()
                            last_ping = time.time()
            except (BrokenPipeError, ConnectionResetError, OSError):
                pass
            finally:
                with st.lock:
                    if q in st.subs:
                        st.subs.remove(q)

        def _write_event(self, eid, ev, data):
            payload = json.dumps({"ts": time.strftime("%Y-%m-%dT%H:%M:%S"), "event": ev, "data": data})
            self.wfile.write(f"id: {eid}\nevent: {ev}\ndata: {payload}\n\n".encode())
            self.wfile.flush()

        def _fake(self, p):
            try:
                body = self._body()
            except ValueError:
                return self._json({"ok": False}, 400)
            if p == "/__fake/emit":
                if body.get("event") == "camera.motion":
                    st.motion_count += 1
                    body.setdefault("data", {}).setdefault("count", st.motion_count)
                st.emit(body["event"], body.get("data", {}))
                return self._json({"ok": True})
            if p == "/__fake/state":
                if "media_state" in body:
                    st.media["elapsed"], st.media["at"] = st.elapsed(), time.time()
                    st.media["state"] = body["media_state"]
                if "volume" in body:
                    st.media["volume"] = int(body["volume"])
                return self._json({"ok": True})
            return self._json({"ok": False}, 404)

    return H


class Server(ThreadingHTTPServer):
    allow_reuse_address = True
    daemon_threads = True


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=8888)
    ap.add_argument("--password", default="rpicore")
    ap.add_argument("--mode", choices=["login_only", "acl"], default="login_only")
    ap.add_argument("--role", choices=list(ROLES), default="default", help="role of the client in --mode acl")
    ap.add_argument("--perms", default=None, help="rights of its own, comma separated (empty = none)")
    ap.add_argument("--feed-seconds", type=float, default=6.0)
    ap.add_argument("--with-s1", action="store_true")
    ap.add_argument("--with-s2", action="store_true")
    ap.add_argument("--with-s3", action="store_true")
    ap.add_argument("-v", "--verbose", action="store_true")
    args = ap.parse_args()
    st = State(args)
    srv = Server((args.host, args.port), make_handler(st))
    print(f"fake rpicore on http://{args.host}:{args.port}  password={args.password!r} mode={args.mode}"
          f" S1={args.with_s1} S2={args.with_s2} S3={args.with_s3}", flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()

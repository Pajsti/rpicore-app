#!/usr/bin/env python3
"""Contract tests: the fake server must behave like the REAL rpicore (see API_MAPPING.md)."""
import json
import subprocess
import sys
import threading
import time
import unittest
import urllib.error
import urllib.request
from http.cookiejar import CookieJar
from pathlib import Path

HERE = Path(__file__).parent
PORT = 18888
BASE = f"http://127.0.0.1:{PORT}"


def start(*flags):
    try:
        urllib.request.urlopen(BASE + "/manifest.webmanifest", timeout=0.5)
        raise RuntimeError(f"port {PORT} je obsazený jiným serverem – testy by běžely proti němu")
    except urllib.error.URLError:
        pass
    p = subprocess.Popen([sys.executable, str(HERE / "fake_rpicore.py"), "--port", str(PORT),
                          "--feed-seconds", "1", *flags], stdout=subprocess.PIPE)
    for _ in range(50):
        try:
            urllib.request.urlopen(BASE + "/manifest.webmanifest", timeout=0.5)
            return p
        except Exception:
            time.sleep(0.1)
    p.kill()
    raise RuntimeError("fake server did not start")


class Client:
    def __init__(self):
        self.jar = CookieJar()
        self.op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))

    def req(self, path, body=None, headers=None):
        data = None if body is None else json.dumps(body).encode()
        r = urllib.request.Request(BASE + path, data=data, headers={
            "Content-Type": "application/json", **(headers or {})})
        try:
            with self.op.open(r, timeout=5) as resp:
                return resp.status, resp.read(), dict(resp.headers)
        except urllib.error.HTTPError as e:
            return e.code, e.read(), dict(e.headers)

    def j(self, path, body=None, **kw):
        code, raw, _ = self.req(path, body, **kw)
        return code, json.loads(raw)

    def login(self, pw="rpicore", remember=True):
        return self.j("/api/login", {"password": pw, "remember": remember})

    def call(self, m, meth, args=None):
        return self.j("/api/call", {"module": m, "method": meth, "args": args or []})


class Base(unittest.TestCase):
    flags = ()

    @classmethod
    def setUpClass(cls):
        cls.proc = start(*cls.flags)

    @classmethod
    def tearDownClass(cls):
        cls.proc.kill()
        cls.proc.wait()


class TestAuth(Base):
    def test_public_manifest_fingerprint(self):
        code, d = Client().j("/manifest.webmanifest")
        self.assertEqual((code, d["id"]), (200, "/rpicore"))

    def test_unauth_is_401_json(self):
        code, d = Client().j("/api/status")
        self.assertEqual(code, 401)
        self.assertEqual(d, {"ok": False, "error": "unauthorized"})

    def test_wrong_password_is_http200_ok_false_without_error(self):
        c = Client()
        code, d = c.login("nope")
        self.assertEqual((code, d), (200, {"ok": False}))

    def test_login_sets_httponly_cookie_and_status_works(self):
        c = Client()
        code, d = c.login()
        self.assertEqual((code, d), (200, {"ok": True}))
        _, _, h = c.req("/api/status")
        code, st = c.j("/api/status")
        self.assertEqual(code, 200)
        for k in ("modules", "available", "stats", "advice", "host", "perms", "is_admin", "client_ip"):
            self.assertIn(k, st)

    def test_set_cookie_flags(self):
        c = Client()
        _, _, h = c.req("/api/login", {"password": "rpicore", "remember": True},
                        {"X-Forwarded-Proto": "https"})
        sc = h["Set-Cookie"]
        self.assertIn("HttpOnly", sc)
        self.assertIn("Max-Age=2592000", sc)
        self.assertIn("Secure", sc)

    def test_restart_drops_sessions(self):
        c = Client()
        c.login()
        self.assertEqual(c.j("/api/status")[0], 200)
        self.assertTrue(c.j("/api/server", {"action": "restart"})[1]["ok"])
        self.assertEqual(c.j("/api/status")[0], 401)       # client must silently re-login
        c.login()
        self.assertEqual(c.j("/api/status")[0], 200)


class TestLockout(Base):
    def test_five_failures_lock_with_429(self):
        c = Client()
        for _ in range(5):
            self.assertEqual(c.login("bad")[1], {"ok": False})
        code, d = c.login("rpicore")                       # even correct pw is refused while locked
        self.assertEqual((code, d["error"]), (429, "locked"))


class TestCall(Base):
    def setUp(self):
        self.c = Client()
        # reset lock state is per-process; this class has its own server instance
        self.c.login()

    def test_module_error_is_http200_ok_false(self):
        code, d = self.c.call("media", "nope")
        self.assertEqual(code, 200)
        self.assertFalse(d["ok"])

    def test_blocked_methods(self):
        for m in ("_private", "start", "stop", "restart", "configure"):
            self.assertFalse(self.c.call("media", m)[1]["ok"], m)

    def test_unknown_module(self):
        self.assertIn("není načtený", self.c.call("smarthome", "get_overview")[1]["error"])

    def test_climate_history(self):
        c = Client()
        c.login()
        self.assertIn("temperature", c.j("/api/status")[1]["climate"])
        r = c.call("utility", "climate_range")[1]["result"]
        self.assertGreater(r["to"] - r["from"], 59 * 86400)
        self.assertLessEqual(len(r["points"]), 300)
        r = c.call("utility", "climate_range", [r["to"] - 7200, r["to"], 300])[1]["result"]
        self.assertEqual(r["step"], 300)
        self.assertIn(len(r["points"]), (0, 23, 24, 25))

    def test_set_volume_roundtrip_and_clamp(self):
        self.assertTrue(self.c.call("media", "set_volume", [150])[1]["ok"])
        self.assertEqual(self.c.call("media", "get_volume")[1]["result"], 100)

    def test_pause_is_toggle(self):
        self.c.call("media", "play")
        self.c.call("media", "pause")
        self.assertEqual(self.c.j("/api/status")[1]["media"]["state"], "pause")
        self.c.call("media", "pause")
        self.assertEqual(self.c.j("/api/status")[1]["media"]["state"], "play")

    def test_feed_now_not_idempotent(self):
        self.assertEqual(self.c.call("fishfeeder", "feed_now")[1]["result"], {"ok": True})
        second = self.c.call("fishfeeder", "feed_now")[1]["result"]   # the case retry must never create
        self.assertEqual(second, {"ok": False, "error": "Krmení už běží"})

    def test_rules_with_more_conditions_and_actions(self):
        call = lambda m, *a: self.c.call("automation", m, list(a))[1]
        self.assertIn("camera:away", [x["cmd"] for x in call("rule_commands")["result"]["actions"]])
        rule = call("add_rule", "Ráno", ["time:7:00", "day:mon-fri"], ["camera:home"], "all")["result"]
        self.assertTrue(call("update_rule", rule["id"], "Ráno", ["time:6:30"], ["camera:home", "module:fishfeeder:feed_now"], "all")["ok"])
        self.assertFalse(call("add_rule", "", "time:7:00", "camera:home")["ok"])
        self.assertTrue(call("toggle_rule", rule["id"], False)["ok"])
        got, = call("list_rules")["result"]
        self.assertEqual((got["id"], got["triggers"], len(got["actions"]), got["enabled"]), (rule["id"], ["time:6:30"], 2, False))
        self.assertTrue(call("remove_rule", rule["id"])["ok"])
        self.assertEqual(call("list_rules")["result"], [])

    def test_camera_status_leaks_stream_token(self):
        r = self.c.call("camera", "get_status_info")[1]["result"]
        self.assertIn("stream_token", r)                   # client must redact/ignore this

    def test_media_status_has_no_album_without_s3(self):
        m = self.c.j("/api/status")[1]["media"]
        for k in ("album", "file", "songid", "repeat", "random"):
            self.assertNotIn(k, m)
        for k in ("source", "state", "title", "artist", "radio", "elapsed", "duration", "volume", "pos", "qlen"):
            self.assertIn(k, m)

    def test_system_actions(self):
        self.assertEqual((True, False), self.system("fan"))
        self.assertEqual((True, True), self.system("fan_on"))
        self.assertTrue(self.c.j("/api/system", {"action": "mytail_set", "key": "funnel", "on": True})[1]["funnel"])
        self.assertFalse(self.c.j("/api/system", {"action": "rm"})[1]["ok"])

    def system(self, action):
        d = self.c.j("/api/system", {"action": action})[1]
        return d["ok"], d["on"]

    def test_unknown_routes_404_and_no_ws_no_sse_events(self):
        for p in ("/api/events/stream", "/api/media/cover", "/ws", "/api/system/status"):
            self.assertEqual(self.c.req(p)[0], 404, p)


class TestPerms(Base):
    flags = ("--mode", "acl")

    def test_acl_mode_gives_empty_perms_and_403(self):
        c = Client()
        c.login()
        st = c.j("/api/status")[1]
        self.assertEqual(st["perms"], [])
        self.assertNotIn("media", st)
        code, d = c.call("media", "play")
        self.assertEqual((code, d["perm"], d["module"]), (403, "modules", "media"))


class TestRoles(Base):
    flags = ("--mode", "acl", "--role", "editor")

    def test_editor_changes_settings_but_runs_nothing(self):
        c = Client()
        c.login()
        st = c.j("/api/status")[1]
        self.assertEqual((st["role"], "modules" in st["perms"], "media" in st), ("editor", False, True))
        self.assertEqual(c.j("/api/config/camera", {"motion.zones": []})[0], 200)
        self.assertEqual(c.j("/api/config/camera", {"timestamp_live": True})[1]["perm"], "admin")
        for path, body in (("/api/module", {"module": "media", "action": "stop"}), ("/api/shell", {"cmd": "id"}),
                           ("/api/system", {"action": "reboot"}), ("/api/acl/role", {"role": "read", "perms": []})):
            self.assertEqual(c.j(path, body)[0], 403, path)


class TestOwnRights(Base):
    flags = ("--mode", "acl", "--perms", "config:camera,admin")

    def test_right_for_one_module_and_changed_roles(self):
        c = Client()
        c.login()
        self.assertEqual(c.j("/api/config/camera")[0], 200)
        self.assertEqual(c.j("/api/config/media")[1]["module"], "media")
        self.assertTrue(c.j("/api/acl/role", {"role": "read", "perms": ["read", "config:media"]})[1]["ok"])
        self.assertEqual(c.j("/api/acl")[1]["roles"]["read"], {"perms": ["read", "config:media"], "changed": True})
        self.assertFalse(c.j("/api/acl/set", {"ip": "192.168.1.50", "role": "read"})[1]["ok"])     # the last admin
        self.assertTrue(c.j("/api/acl/set", {"ip": "127.0.0.1", "role": "read"})[1]["ok"])
        self.assertEqual(c.j("/api/config/media")[0], 200)


class TestS1(Base):
    flags = ("--with-s1", "--with-s2", "--with-s3")

    def test_sse_ids_and_resume(self):
        c = Client()
        c.login()
        cookie = "; ".join(f"{k.name}={k.value}" for k in c.jar)
        got = []

        def read(headers, need=2):
            r = urllib.request.Request(BASE + "/api/events/stream", headers=headers)
            with urllib.request.urlopen(r, timeout=5) as resp:
                end = time.time() + 2.5
                buf = b""
                while time.time() < end:
                    line = resp.readline()
                    buf += line
                    if b"camera.motion" in line and line.startswith(b"event:"):
                        pass
                    if line.strip() == b"" and b"data:" in buf:
                        got.append(buf.decode())
                        buf = b""
                        if len(got) >= need:
                            return

        t = threading.Thread(target=read, args=({"Cookie": cookie},))
        t.start()
        time.sleep(0.5)
        for _ in range(2):
            c.j("/__fake/emit", {"event": "camera.motion", "data": {}})
        t.join()
        self.assertEqual(len(got), 2)
        ids = [int(x.split("id: ")[1].split("\n")[0]) for x in got]
        self.assertEqual(ids[1], ids[0] + 1)
        # resume: connect with Last-Event-ID = first -> gets the second again
        got.clear()
        t = threading.Thread(target=read, args=({"Cookie": cookie, "Last-Event-ID": str(ids[0])}, 1))
        t.start()
        t.join()
        self.assertTrue(got and f"id: {ids[1]}" in got[0])

    def test_s3_and_s2(self):
        c = Client()
        c.login()
        m = c.j("/api/status")[1]["media"]
        self.assertEqual(m["album"], "Album")
        code, raw, h = c.req("/api/media/cover?file=x")
        self.assertEqual((code, h["Content-Type"]), (200, "image/png"))


if __name__ == "__main__":
    unittest.main(verbosity=2)

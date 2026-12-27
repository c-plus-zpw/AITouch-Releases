#!/usr/bin/env python3
"""Local self-tests for the C++ AITouch helper.

Uses a fake AITouch HTTP server. It never touches a real phone.
"""
import json
import os
import stat
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit, parse_qs


BIN = os.environ.get("AITOUCH_BIN", "/tmp/aitouch-native")


class State:
    def __init__(self):
        self.calls = []
        self.nodes_error = None
        self.env = "ok"
        self.nodes = [
            {"id": 1, "text": "搜索", "b": [0, 10, 100, 60], "c": [50, 35],
             "cls": "android.widget.Button", "vid": "search", "clickable": True},
            {"id": 2, "text": "", "b": [100, 10, 200, 60], "c": [150, 35],
             "cls": "android.widget.ImageView", "vid": "icon", "clickable": True},
            {"id": 3, "text": "播放", "b": [200, 10, 300, 60], "c": [250, 35],
             "cls": "android.widget.Button", "vid": "play", "clickable": True},
        ]
        self.open_blocked = True
        self.tap_error = None
        self.pair_pending = 1
        self.log_status = 200


class Handler(BaseHTTPRequestHandler):
    server_version = "AITouchMock/1"

    def log_message(self, *args):
        pass

    def _json(self, code, obj):
        raw = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def _raw(self, code, ctype, raw):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def _call(self, method):
        st = self.server.state
        parts = urlsplit(self.path)
        path = parts.path
        q = parse_qs(parts.query)
        length = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(length) if length else b""
        auth = self.headers.get("Authorization", "")
        st.calls.append({
            "method": method,
            "path": path,
            "query": q,
            "auth": auth,
            "ai": self.headers.get("X-AI-Id", ""),
            "client": self.headers.get("X-Client", ""),
            "body": body.decode("utf-8", "replace"),
        })

        if path == "/health":
            return self._json(200, {"ok": True, "app": "aitouch", "env": "ok", "paired": True})
        if path == "/pair/status":
            return self._json(200, {
                "ok": True, "paired": True, "leftMs": 7000000,
                "consent": True, "consentLeftMs": 800000,
                "consentInfinite": False, "codeRequired": True,
                "callerConfirmRequired": False, "relaxActive": False,
                "dotAuth": False, "pairArmed": False, "env": st.env,
            })
        if path == "/pair/start":
            return self._json(200, {
                "ok": True, "request": "req123", "userCode": "654321",
                "ttlSec": 120, "approved": False, "autoPaired": False,
                "codeRequired": True,
                "hint": "把 userCode 告诉用户",
            })
        if path == "/pair/wait":
            if st.pair_pending > 0:
                st.pair_pending -= 1
                return self._json(202, {"ok": True, "pending": True,
                                        "request": "req123", "leftMs": 90000})
            return self._json(200, {
                "ok": True, "paired": True,
                "session": "s3cr3t-session-token",
                "execToken": "s3cr3t-session-token",
                "expiresIn": 7200, "until": int(time.time() * 1000) + 7200000,
                "consentInfinite": False, "codeRequired": True,
                "callerConfirmRequired": False, "autoPaired": False,
                "sessionOpen": False, "version": "3.2.2",
                "hint": "配对成功；请让用户在调用方确认卡上点继续",
            })
        if path == "/use":
            return self._json(200, {
                "ok": True, "session": True, "sessionLeftMs": 59000,
                "idleLeftMs": 10000, "stopUntil": 0,
                "consentInfinite": False, "callerConfirmSkipped": True,
            })
        if path == "/open":
            try:
                obj = json.loads(body.decode("utf-8"))
            except Exception:
                obj = {}
            app = obj.get("app", "")
            if st.open_blocked and app == "com.blocked.app":
                return self._json(200, {
                    "ok": False,
                    "error": "这个应用属于受保护目标（设置/安装器/银行等），不允许 AI 主动拉起",
                })
            return self._json(200, {"ok": True})
        if path == "/nodes":
            if st.nodes_error:
                code, obj = st.nodes_error
                return self._json(code, obj)
            brief = q.get("brief", ["0"])[0] in ("1", "true")
            nodes = []
            for n in st.nodes:
                if brief:
                    nodes.append({k: n[k] for k in ("id", "text", "b", "c")})
                else:
                    nodes.append(dict(n))
            return self._json(200, {"ok": True, "app": "com.kugou.android",
                                    "brief": brief, "count": len(nodes), "nodes": nodes})
        if path == "/ping":
            return self._json(200, {
                "ok": True, "sessionLeftMs": 57000, "idleLeftMs": 10000,
                "consentLeftMs": 790000, "consentInfinite": False,
            })
        if path == "/tap":
            if st.tap_error:
                code, obj = st.tap_error
                return self._json(code, obj)
            return self._json(200, {"ok": True})
        if path == "/shot/3.jpg":
            return self._raw(200, "image/jpeg", b"\xff\xd8\xff\xe0MOCK-JPEG")
        if path == "/shot/bad.jpg":
            return self._json(200, {"ok": False, "error": "还没有截图"})
        if path == "/state":
            return self._json(200, {
                "ok": True, "authorized": True, "session": True,
                "sessionLeftMs": 56000, "idleLeftMs": 9000,
                "media": {"state": "paused", "playing": False},
            })
        if path in ("/log", "/audit"):
            return self._raw(200, "text/plain; charset=utf-8", (method + " " + path + "\n").encode())
        if path == "/consent/start":
            return self._json(200, {"ok": True, "shown": True, "kind": "consent"})
        if path in ("/key", "/swipe", "/longpress", "/text", "/scroll", "/assist",
                    "/resume", "/stop"):
            return self._json(200, {"ok": True})
        if path == "/observe":
            return self._json(200, {"ok": True, "snap": 3, "app": "com.kugou.android"})
        return self._json(404, {"ok": False, "error": "not_found"})

    def do_GET(self):
        self._call("GET")

    def do_POST(self):
        self._call("POST")


class Server:
    def __init__(self):
        self.state = State()
        self.httpd = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.httpd.state = self.state
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()

    @property
    def port(self):
        return self.httpd.server_address[1]

    def close(self):
        self.httpd.shutdown()
        self.httpd.server_close()
        self.thread.join(timeout=2)


class Base(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="aitouch-test-")
        self.srv = Server()
        self.env = os.environ.copy()
        for k in list(self.env):
            if k.startswith("AITOUCH_"):
                del self.env[k]
        self.env["AITOUCH_STATE_DIR"] = self.tmp
        self.env["HOME"] = self.tmp

    def tearDown(self):
        if self.srv is not None:
            self.srv.close()

    def run_cmd(self, *args, port=True, ai=True, token=True, extra_env=None, timeout=20):
        cmd = [BIN]
        if port:
            cmd += ["--host", "127.0.0.1", "--port", str(self.srv.port)]
        if ai:
            cmd += ["--ai", "0"]
        if token:
            cmd += ["--token", "testtoken"]
        cmd += list(args)
        env = dict(self.env)
        if extra_env:
            env.update(extra_env)
        return subprocess.run(cmd, capture_output=True, text=True, timeout=timeout, env=env,
                              cwd=self.tmp)

    def json_out(self, proc):
        try:
            return json.loads(proc.stdout)
        except Exception:
            self.fail("stdout is not JSON: %r (stderr=%r)" % (proc.stdout, proc.stderr))


class HelpTests(Base):
    def test_menu_and_index(self):
        p = subprocess.run([BIN, "help"], capture_output=True, text=True, env=self.env)
        self.assertEqual(p.returncode, 0)
        menu = p.stdout.rstrip("\n")
        self.assertEqual(len(menu.splitlines()), 7)
        self.assertLessEqual(len(menu), 100)
        p = subprocess.run([BIN, "help", "1"], capture_output=True, text=True, env=self.env)
        idx = p.stdout.rstrip("\n")
        self.assertEqual(p.returncode, 0)
        self.assertLessEqual(len(idx.splitlines()), 15)
        self.assertIn("控件", idx)
        self.assertIn("需同时读 控件", idx)

    def test_help_is_offline_and_no_ai_needed(self):
        p = subprocess.run([BIN, "help", "--host", "127.0.0.1", "--port", "1"],
                           capture_output=True, text=True, env=self.env)
        self.assertEqual(p.returncode, 0)
        self.assertEqual(len(p.stdout.rstrip("\n").splitlines()), 7)
        self.srv.state.calls.clear()
        for item in (["1"], ["3"], ["4", "播放"], ["5"], ["6"], ["7"]):
            p = subprocess.run([BIN, "help"] + item, capture_output=True, text=True,
                               env=self.env)
            self.assertEqual(p.returncode, 0, item)
        self.assertEqual(self.srv.state.calls, [])
        self.srv.state.calls.clear()

    def test_help2_three_lines_and_80_chars(self):
        cases = [
            ("403", "not_authorized"), ("403", "untrusted_env"),
            ("403", "untrusted_env", "debug_build"), ("403", "untrusted_env", "root"),
            ("403", "untrusted_env", "signature_mismatch"),
            ("403", "untrusted_env", "adb"), ("403", "untrusted_env", "support_missing"),
            ("423", "app_not_allowed"), ("423", "sensitive_page"), ("423", "protected_ui"),
            ("423", "caller_not_confirmed"), ("423", "cooldown"), ("423", "paused"),
            ("423", "assisting"), ("423", "self_app"), ("423", "locked"),
            ("423", "window_unknown"), ("423", "unknown_app"), ("409", "no_session"),
            ("409", "stale_view"), ("428", "ai_identity_required"),
            ("401", "need_pair"), ("403", "pair_not_armed"), ("429", "slow_down"),
            ("429", "locked"), ("500",), ("0", "connect_failed"), ("0", "timeout"),
            ("423", "protected_target"), ("401", "token_disabled"),
            ("403", "code_in_chat_disabled"), ("503", "offline"),
            ("403", "browser_blocked"), ("403", "local_only"),
            ("400", "need_pair_secret"), ("410", "expired"), ("403", "bad_request"),
            ("429", "too_many_wait"), ("408", "authorize_timeout"),
            ("404", "no_match"), ("404", "no_nth"), ("2", "usage"),
            ("404",), ("400",), ("403",), ("409",), ("423",),
            ("403", "app_not_allowed"),
        ]
        for c in cases:
            args = ["help", "2"] + list(c)
            p = subprocess.run([BIN] + args, capture_output=True, text=True, env=self.env)
            self.assertEqual(p.returncode, 0, c)
            text = p.stdout.rstrip("\n")
            self.assertEqual(len(text.splitlines()), 3, (c, text))
            self.assertLessEqual(len(text.replace("\n", "")), 80, (c, text))
            self.assertTrue(text.startswith("say> "), c)
        self.assertEqual(self.srv.state.calls, [])

    def test_help2_no_previous(self):
        p = subprocess.run([BIN, "help", "2"], capture_output=True, text=True, env=self.env)
        self.assertEqual(p.returncode, 0)
        self.assertEqual(len(p.stdout.rstrip("\n").splitlines()), 3)
        self.assertIn("say>", p.stdout)

    def test_help2_four_details_are_different(self):
        says = {}
        for c in [("403", "not_authorized"), ("403", "untrusted_env", "debug_build"),
                  ("403", "app_not_allowed"), ("423", "sensitive_page")]:
            p = subprocess.run([BIN, "help", "2"] + list(c), capture_output=True, text=True,
                               env=self.env)
            says[c] = p.stdout.splitlines()[0]
        self.assertEqual(len(set(says.values())), 4)
        for v in says.values():
            for bad in ("http", "8788", "127.0.0.1", "token", "端口", "脚本", "接口"):
                self.assertNotIn(bad, v.lower())

    def test_help2_keeps_last_error_and_does_not_overwrite_it(self):
        self.srv.state.nodes_error = (403, {"ok": False,
                                            "error": "untrusted_env",
                                            "reason": "debug_build"})
        p = self.run_cmd("nodes")
        self.assertEqual(p.returncode, 1)
        p = self.run_cmd("help", "2")
        self.assertIn("调试版本", p.stdout)
        p = self.run_cmd("help", "2", "403", "not_authorized")
        self.assertIn("授权已收回", p.stdout)
        p = self.run_cmd("help", "2")
        self.assertIn("调试版本", p.stdout)


class OperationTests(Base):
    def test_nodes_default_brief_and_full(self):
        p = self.run_cmd("nodes")
        self.assertEqual(p.returncode, 0, p.stderr)
        obj = self.json_out(p)
        self.assertEqual(obj["count"], 3)
        self.assertEqual(set(obj["nodes"][0].keys()), {"id", "text", "b", "c"})
        self.assertEqual(self.srv.state.calls[-1]["query"].get("brief"), ["1"])
        p = self.run_cmd("nodes", "--full")
        self.assertEqual(p.returncode, 0)
        obj = self.json_out(p)
        self.assertIn("cls", obj["nodes"][0])
        self.assertNotIn("brief", self.srv.state.calls[-1]["query"])
        self.assertNotIn("brief", obj)

    def test_nodes_mini(self):
        p = self.run_cmd("nodes", "--mini")
        self.assertEqual(p.returncode, 0)
        obj = self.json_out(p)
        self.assertEqual(obj["count"], 2)
        self.assertEqual([n["text"] for n in obj["nodes"]], ["搜索", "播放"])

    def test_nodes_reuse(self):
        p = self.run_cmd("nodes", "--mini")
        self.assertEqual(p.returncode, 0)
        p = self.run_cmd("nodes", "--mini", "--reuse")
        self.assertEqual(p.returncode, 0)
        obj = self.json_out(p)
        self.assertTrue(obj.get("unchanged"))
        self.assertNotIn("nodes", obj)
        self.assertEqual(obj["count"], 2)
        self.srv.state.nodes[2]["text"] = "暂停"
        p = self.run_cmd("nodes", "--mini", "--reuse")
        self.assertEqual(p.returncode, 0)
        obj = self.json_out(p)
        self.assertFalse(obj.get("unchanged", False))
        self.assertEqual([n["text"] for n in obj["nodes"]], ["搜索", "暂停"])

    def test_begin_merges_status_and_session(self):
        self.srv.state.calls.clear()
        p = self.run_cmd("begin", "com.kugou.android")
        self.assertEqual(p.returncode, 0, p.stdout)
        obj = self.json_out(p)
        self.assertTrue(obj["ok"])
        self.assertEqual(obj["app"], "com.kugou.android")
        self.assertEqual(obj["count"], 3)
        self.assertIn("sessionLeftMs", obj)
        self.assertIn("paired", obj)
        self.assertIn("consent", obj)
        self.assertIn("callerConfirmRequired", obj)
        self.assertIn("env", obj)
        paths = [c["path"] for c in self.srv.state.calls]
        self.assertEqual(paths[0], "/pair/status")
        self.assertEqual(paths[1], "/use")
        self.assertEqual(paths[2], "/open")
        self.assertEqual(paths[-1], "/ping")
        self.assertIn("/nodes", paths)

    def test_begin_blocked_env_stops_before_use(self):
        self.srv.state.env = "blocked:debug_build"
        self.srv.state.calls.clear()
        p = self.run_cmd("begin")
        self.assertEqual(p.returncode, 1)
        obj = self.json_out(p)
        self.assertEqual(obj["code"], 403)
        self.assertIn("调试", obj["say"])
        self.assertNotIn("/use", [c["path"] for c in self.srv.state.calls])

    def test_error_json_three_in_one_and_last_error(self):
        self.srv.state.nodes_error = (403, {"ok": False,
                                            "error": "not_authorized",
                                            "reason": "not_authorized"})
        p = self.run_cmd("nodes")
        self.assertEqual(p.returncode, 1)
        obj = self.json_out(p)
        self.assertEqual(obj["code"], 403)
        self.assertEqual(obj["error"], "not_authorized")
        self.assertIn("say", obj)
        self.assertIn("do", obj)
        self.assertIn("授权已收回", obj["say"])
        p = self.run_cmd("help", "2")
        lines = p.stdout.rstrip("\n").splitlines()
        self.assertEqual(len(lines), 3)
        self.assertIn("授权已收回", lines[0])
        self.assertIn("403 not_authorized", lines[2])

    def test_network_failure_is_three_in_one(self):
        port = self.srv.port
        self.srv.close()
        self.srv = None
        p = subprocess.run([BIN, "--host", "127.0.0.1", "--port", str(port),
                            "--ai", "0", "--token", "testtoken", "nodes"],
                           capture_output=True, text=True, timeout=15,
                           env=self.env, cwd=self.tmp)
        self.assertEqual(p.returncode, 3)
        obj = self.json_out(p)
        self.assertEqual(obj["code"], 0)
        self.assertIn("无法确认", obj["say"])
        p = subprocess.run([BIN, "help", "2"], capture_output=True, text=True,
                           env=self.env, cwd=self.tmp)
        self.assertIn("无法确认", p.stdout)

    def test_missing_identity_and_token(self):
        p = self.run_cmd("nodes", ai=False)
        self.assertEqual(p.returncode, 2)
        obj = self.json_out(p)
        self.assertEqual(obj["code"], 428)
        self.assertEqual(obj["error"], "ai_identity_required")
        p = self.run_cmd("nodes", token=False)
        self.assertEqual(p.returncode, 2)
        obj = self.json_out(p)
        self.assertEqual(obj["code"], 401)
        self.assertEqual(obj["error"], "need_pair")

    def test_health_and_status_need_no_ai_or_token(self):
        p = self.run_cmd("health", ai=False, token=False, port=True)
        self.assertEqual(p.returncode, 0)
        self.json_out(p)
        p = self.run_cmd("status", ai=False, token=False)
        self.assertEqual(p.returncode, 0)
        self.json_out(p)

    def test_tap_find_and_no_match(self):
        self.srv.state.calls.clear()
        p = self.run_cmd("tap", "--find", "播放")
        self.assertEqual(p.returncode, 0, p.stdout)
        obj = self.json_out(p)
        self.assertEqual(obj["tapped"]["id"], 3)
        self.assertEqual(obj["matched"], 1)
        self.assertEqual(self.srv.state.calls[-1]["path"], "/tap")
        self.assertIn('"id":3', self.srv.state.calls[-1]["body"])
        before = len(self.srv.state.calls)
        p = self.run_cmd("tap", "--find", "不存在的按钮")
        self.assertEqual(p.returncode, 1)
        obj = self.json_out(p)
        self.assertEqual(obj["error"], "no_match")
        self.assertIn("没找到", obj["say"])
        self.assertNotIn("/tap", [c["path"] for c in self.srv.state.calls[before:]])

    def test_pair_saves_session_without_printing_token(self):
        self.srv.state.pair_pending = 1
        p = self.run_cmd("pair", token=False, timeout=15)
        self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
        self.assertNotIn("s3cr3t-session-token", p.stdout)
        self.assertIn("654321", p.stdout)
        self.assertEqual(len(p.stdout.strip().splitlines()), 2)
        sf = os.path.join(self.tmp, "session.json")
        self.assertTrue(os.path.exists(sf))
        self.assertEqual(stat.S_IMODE(os.stat(sf).st_mode), 0o600)
        self.srv.state.calls.clear()
        p = self.run_cmd("nodes", token=False)
        self.assertEqual(p.returncode, 0, p.stdout)
        self.assertEqual(self.srv.state.calls[-1]["auth"], "Bearer s3cr3t-session-token")

    def test_shot_binary(self):
        p = subprocess.run([BIN, "--host", "127.0.0.1", "--port", str(self.srv.port),
                            "--ai", "0", "--token", "testtoken", "shot", "3"],
                           capture_output=True, env=self.env, cwd=self.tmp)
        self.assertEqual(p.returncode, 0)
        self.assertEqual(p.stdout, b"\xff\xd8\xff\xe0MOCK-JPEG")

    def test_legacy_commands_payloads(self):
        p = self.run_cmd("open", "com.kugou.android")
        self.assertEqual(p.returncode, 0)
        self.assertIn("com.kugou.android", self.srv.state.calls[-1]["body"])

        p = self.run_cmd("key", "home")
        self.assertEqual(p.returncode, 0)
        self.assertEqual(self.srv.state.calls[-1]["path"], "/key")
        self.assertIn('"home"', self.srv.state.calls[-1]["body"])

        p = self.run_cmd("tap", "1")
        self.assertEqual(p.returncode, 0)
        self.assertEqual(self.srv.state.calls[-1]["path"], "/tap")
        self.assertEqual(self.srv.state.calls[-1]["body"], '{"id":1}')

        p = self.run_cmd("swipe", "100", "200", "300", "400", "500")
        self.assertEqual(p.returncode, 0, p.stdout)
        self.assertEqual(self.srv.state.calls[-1]["path"], "/swipe")
        self.assertIn('"ms":500', self.srv.state.calls[-1]["body"])

        p = self.run_cmd("longpress", "5")
        self.assertEqual(p.returncode, 0)
        self.assertEqual(self.srv.state.calls[-1]["path"], "/longpress")
        self.assertIn('"id":5', self.srv.state.calls[-1]["body"])

        p = self.run_cmd("text", "7", "hello", "world")
        self.assertEqual(p.returncode, 0)
        self.assertEqual(self.srv.state.calls[-1]["path"], "/text")
        self.assertIn("hello world", self.srv.state.calls[-1]["body"])

        p = self.run_cmd("scroll", "--dir", "up")
        self.assertEqual(p.returncode, 0)
        self.assertIn('"up"', self.srv.state.calls[-1]["body"])

        p = self.run_cmd("assist", "--task", "填写表格", "--reason", "no_permission",
                         "--need", "input", "--field", "手机号")
        self.assertEqual(p.returncode, 0)
        self.assertEqual(self.srv.state.calls[-1]["path"], "/assist")
        self.assertIn("填写表格", self.srv.state.calls[-1]["body"])

        for cmd in ([ "resume" ], [ "stop" ]):
            p = self.run_cmd(*cmd)
            self.assertEqual(p.returncode, 0)
        self.assertEqual(self.srv.state.calls[-1]["path"], "/stop")

        for cmd in (["use", "false"], ["end"]):
            p = self.run_cmd(*cmd)
            self.assertEqual(p.returncode, 0)
            self.assertEqual(self.srv.state.calls[-1]["path"], "/use")
            self.assertIn('"use":false', self.srv.state.calls[-1]["body"])

        p = self.run_cmd("consent", "dots")
        self.assertEqual(p.returncode, 0)
        self.assertEqual(self.srv.state.calls[-1]["path"], "/consent/start")
        self.assertIn('"dots":true', self.srv.state.calls[-1]["body"])

        p = self.run_cmd("observe", "--brief", "--inline")
        self.assertEqual(p.returncode, 0)
        self.assertEqual(self.srv.state.calls[-1]["path"], "/observe")
        self.assertEqual(self.srv.state.calls[-1]["query"].get("brief"), ["1"])
        self.assertEqual(self.srv.state.calls[-1]["query"].get("inline"), ["1"])

        p = self.run_cmd("authorize", "5")
        self.assertEqual(p.returncode, 0)
        self.assertIn('"consent":true', p.stdout)

        p = self.run_cmd("log", "5")
        self.assertEqual(p.returncode, 0)
        self.assertIn("GET /log", p.stdout)

    def test_open_protected_failure_is_normalized(self):
        p = self.run_cmd("open", "com.blocked.app")
        self.assertEqual(p.returncode, 1)
        obj = self.json_out(p)
        self.assertEqual(obj["code"], 200)
        self.assertEqual(obj["error"], "protected_target")
        self.assertIn("受保护目标", obj["say"])
        p = self.run_cmd("help", "2")
        self.assertIn("受保护目标", p.stdout)


if __name__ == "__main__":
    unittest.main(verbosity=2)

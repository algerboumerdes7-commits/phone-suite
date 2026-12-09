#!/usr/bin/env python3
"""A tiny stand-in for the Cloudflare relay: hands the app a list of requests and records what it answers."""
import base64, json, sys, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PIN = "123456"
PATHS = ["/api/ping", "/api/device", "/api/selfcheck", "/api/activity", "/api/photos", "/api/videos",
         "/api/sms", "/api/calls", "/api/apps", "/api/apps/running", "/api/alertnum",
         "/api/rec/quick/status", "/api/install/status", "/api/schedule"]
queue = [{"request_id": "t%02d" % i, "action": "http",
          "payload": {"method": "GET", "path": p, "pin": PIN}} for i, p in enumerate(PATHS)]
# a wrong PIN must be refused, not answered
queue.append({"request_id": "badpin", "action": "http", "payload": {"method": "GET", "path": "/api/ping", "pin": "000000"}})
answers, polls, lock = {}, [0], threading.Lock()


class H(BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def _send(self, obj):
        b = json.dumps(obj).encode()
        self.send_response(200); self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)

    def do_GET(self):
        if self.path.startswith("/results"):
            with lock: self._send({"polls": polls[0], "answers": answers, "expected": [c["request_id"] for c in queue_all]})
        else: self._send({"ok": True})

    def do_POST(self):
        n = int(self.headers.get("Content-Length", 0)); body = json.loads(self.rfile.read(n) or b"{}")
        if self.headers.get("Authorization") != "Bearer test-token": self.send_response(401); self.end_headers(); return
        if self.path.startswith("/device/poll"):
            with lock:
                polls[0] += 1
                cmds = queue[:4]; del queue[:4]
            if not cmds: time.sleep(3)
            self._send({"commands": cmds})
        elif self.path.startswith("/device/respond"):
            p = body.get("payload") or {}
            item = {"success": body.get("success"), "error": body.get("error"), "status": p.get("status")}
            if p.get("b64"):
                try: item["body"] = base64.b64decode(p["b64"]).decode("utf-8", "replace")[:300]
                except Exception: pass
            with lock: answers[body.get("request_id")] = item
            self._send({"ok": True})
        else: self._send({"ok": True})


queue_all = list(queue)
ThreadingHTTPServer(("0.0.0.0", 8787), H).serve_forever()

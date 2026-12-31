"""Stands in for an addon and its files while Zapline Stream is tried on an emulator: usage smoke_server.py <folder> <log>.
Its best version of anything is a five-second error clip, as real addons send when something's wrong; the second one is the film."""
import json, os, re, sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

root, log = sys.argv[1], open(sys.argv[2], "a", buffering=1)
HOST = "http://10.0.2.2:8123"   # this computer, as the emulator sees it

class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass
    def answer(self, code, body, kind, extra=()):
        self.send_response(code); self.send_header("Content-Type", kind); self.send_header("Content-Length", str(len(body)))
        for k, v in extra: self.send_header(k, v)
        self.end_headers()
        try: self.wfile.write(body)
        except OSError: pass
    def do_GET(self):
        log.write(f"{self.path} {self.headers.get('Range', '')}\n")
        if self.path == "/manifest.json": return self.answer(200, json.dumps({"id": "smoke", "name": "Smoke", "version": "1", "resources": ["stream"], "types": ["movie", "series"]}).encode(), "application/json")
        m = re.match(r"/stream/\w+/([^/]+)\.json", self.path)
        if m:
            p = m[1].replace("%3A", ":").split(":"); ep = f"S{int(p[1]):02}E{int(p[2]):02}." if len(p) == 3 else ""
            l = [{"name": f"[TB+] Smoke {q}", "title": f"Smoke.{ep}{q}.WEB-DL.x264-{g}\n💾 {s} GB", "url": f"{HOST}/{f}.mkv"} for q, g, s, f in (("1080p", "ONE", 3, "clip"), ("720p", "TWO", 1, "film"))]
            return self.answer(200, json.dumps({"streams": l}).encode(), "application/json")
        f = os.path.join(root, os.path.basename(self.path))
        if not os.path.isfile(f): return self.answer(404, b"", "text/plain")
        size = os.path.getsize(f); r = re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range", "")); a = int(r[1]) if r else 0; z = int(r[2]) if r and r[2] else size - 1
        if a >= size: return self.answer(416, b"", "text/plain")
        with open(f, "rb") as x: x.seek(a); body = x.read(z - a + 1)
        self.answer(206 if r else 200, body, "video/x-matroska", [("Accept-Ranges", "bytes")] + ([("Content-Range", f"bytes {a}-{a + len(body) - 1}/{size}")] if r else []))

ThreadingHTTPServer(("0.0.0.0", 8123), H).serve_forever()

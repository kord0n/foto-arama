"""Yerel deneme: Firestore REST'in kullandığımız iki ucunu taklit eder ve paneli sunar. Veri yalnızca bellektedir."""
import json, os, re
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
DB = {}
OK = re.compile(r"^projects/test/databases/\(default\)/documents/rooms/[0-9a-f]{32}/(state|photos)/[0-9a-z]+$")

class H(SimpleHTTPRequestHandler):
    def __init__(self, *a): super().__init__(*a, directory=os.path.join(os.path.dirname(__file__), "..", "docs"))
    def end_headers(self): self.send_header("Cache-Control", "no-store"); super().end_headers()
    def js(self, code, o):
        b = json.dumps(o).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def do_GET(self):
        if self.path == "/surum.json":  # DENEME_APK: güncelleme denemesinde sunulacak dosya
            return self.js(200, {"tag_name": "v9.9", "assets": [{"name": "fotografli-arama.apk", "browser_download_url": "http://10.0.2.2:8787/yeni.apk"}]})
        if self.path == "/yeni.apk":
            b = open(os.environ["DENEME_APK"], "rb").read()
            self.send_response(200); self.send_header("Content-Length", str(len(b))); self.end_headers(); return self.wfile.write(b)
        if not self.path.startswith("/v1/"): return super().do_GET()
        n = self.path[4:]
        if not OK.match(n): return self.js(403, {"error": {"code": 403}})
        if n not in DB: return self.js(404, {"error": {"code": 404, "message": f'Document "{n}" not found.'}})
        self.js(200, {"name": n, "fields": DB[n]})
    def do_POST(self):
        w = json.loads(self.rfile.read(int(self.headers["Content-Length"])))["writes"]
        for x in w:
            n = x.get("delete") or x["update"]["name"]
            if not OK.match(n) or "update" in x and list(x["update"]["fields"]) != ["d"]: return self.js(403, {"error": {"code": 403}})
            if "update" in x and len(json.dumps(x)) > 1_400_000: return self.js(400, {"error": {"code": 400}})
        for x in w:
            if "delete" in x: DB.pop(x["delete"], None)
            else: DB[x["update"]["name"]] = x["update"]["fields"]
        self.js(200, {})

ThreadingHTTPServer(("127.0.0.1", 8787), H).serve_forever()

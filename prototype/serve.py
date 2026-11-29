#!/usr/bin/env python3
"""Serve the prototype with live reload: python3 prototype/serve.py [port]

Standard library only. HTML pages get a small script that asks /__changed every half second for the newest
modification time in this folder and reloads when it moves on.
"""
import http.server
import os
import sys

ROOT = os.path.dirname(os.path.abspath(__file__))
PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8765
RELOAD = b"""<script>
(() => {
    let seen = null;
    setInterval(async () => {
        try {
            const now = await (await fetch("/__changed", { cache: "no-store" })).text();
            if (seen !== null && now !== seen) location.reload();
            seen = now;
        } catch (e) {}
    }, 500);
})();
</script>
</body>"""


def newest():
    return max(os.path.getmtime(os.path.join(d, f)) for d, _, files in os.walk(ROOT) for f in files)


class Handler(http.server.SimpleHTTPRequestHandler):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, directory=ROOT, **kwargs)

    def do_GET(self):
        path = self.path.split("?")[0].split("#")[0]
        if path == "/__changed":
            return self.reply(str(newest()).encode(), "text/plain")
        if path == "/":
            path = "/settings.html"
        file = os.path.join(ROOT, path.lstrip("/"))
        if path.endswith(".html") and os.path.isfile(file):
            with open(file, "rb") as f:
                return self.reply(f.read().replace(b"</body>", RELOAD, 1), "text/html; charset=utf-8")
        super().do_GET()

    def reply(self, body, kind):
        self.send_response(200)
        self.send_header("Content-Type", kind)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):
        pass  # the polling would fill the terminal


print(f"Prototype on http://localhost:{PORT}/ (live reload)")
http.server.ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()

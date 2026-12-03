import json
import os
import signal
import subprocess
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from urllib.parse import unquote
from uuid import uuid4

SCRIPTS = Path(__file__).parent / "scripts"
TEAMS = {t: os.environ[f"TEAM_{t}_URL"] for t in "ABC" if os.getenv(f"TEAM_{t}_URL")}
ORIGINS = {"http://localhost:18800", "http://127.0.0.1:18800"}
runs = {}


def catalog():
    return {p.name: p for p in sorted(SCRIPTS.glob("*.js")) if p.is_file() and not p.is_symlink()}


def snapshot():
    statuses = {}
    for team, (process, script, stopped) in runs.items():
        code = process.poll()
        state = "중지 중" if stopped else "실행 중"
        if code is not None:
            state = "중지됨" if stopped else ("완료" if code == 0 else "실패")
        statuses[team] = {"script": script, "state": state, "active": code is None}
    scripts = catalog()
    versions = {}
    for name, path in scripts.items():
        try:
            versions[name] = str(path.stat().st_mtime_ns)
        except FileNotFoundError:
            continue
    return {"teams": list(TEAMS), "scripts": list(versions), "versions": versions, "runs": statuses}


class Handler(BaseHTTPRequestHandler):
    def reply(self, status, data):
        self.send_response(status)
        origin = self.headers.get("Origin")
        if origin in ORIGINS:
            self.send_header("Access-Control-Allow-Origin", origin)
        self.send_header("Access-Control-Allow-Headers", "Content-Type")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(json.dumps(data).encode())

    def do_OPTIONS(self):
        self.reply(200, {})

    def do_GET(self):
        if self.path == "/state":
            self.reply(200, snapshot())
        elif self.path.startswith("/scripts/"):
            path = catalog().get(unquote(self.path[len("/scripts/"):]))
            if path is None:
                return self.reply(404, {})
            try:
                source = path.read_text(encoding="utf-8")
            except (OSError, UnicodeError):
                return self.reply(422, {})
            if "from './lib/store-visit.js'" in source:
                try:
                    shared = (SCRIPTS / "lib/store-visit.js").read_text(encoding="utf-8")
                except (OSError, UnicodeError):
                    return self.reply(422, {})
                source += "\n// lib/store-visit.js\n" + shared
            self.reply(200, {"source": source})
        else:
            self.reply(404, {})

    def do_POST(self):
        if self.headers.get("Origin") not in ORIGINS:
            return self.reply(403, {})
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 2048 or self.headers.get_content_type() != "application/json":
                return self.reply(400, {})
            data = json.loads(self.rfile.read(length))
            selected = data["teams"]
            if not isinstance(selected, list) or not selected or not set(selected) <= TEAMS.keys() or len(set(selected)) != len(selected):
                return self.reply(400, {})
        except (KeyError, TypeError, ValueError):
            return self.reply(400, {})
        if self.path == "/start":
            script = data.get("script")
            if not isinstance(script, str) or script not in catalog():
                return self.reply(400, {"message": "사용 가능한 스크립트를 선택하세요."})
            if any(t in runs and runs[t][0].poll() is None for t in selected):
                return self.reply(409, {"message": "이미 실행 중인 팀이 있습니다."})
            started = []
            try:
                for t in selected:
                    proc = subprocess.Popen(["k6", "run", "--quiet", "-o", "experimental-prometheus-rw",
                                             "--tag", f"team={t}", "--tag", f"run={uuid4().hex}", str(catalog()[script])],
                                            env={**os.environ, "BASE_URL": TEAMS[t],
                                                 "K6_PROMETHEUS_RW_SERVER_URL": os.getenv("K6_PROMETHEUS_RW_SERVER_URL", "http://prometheus:9090/api/v1/write"),
                                                 "K6_PROMETHEUS_RW_STALE_MARKERS": "true",
                                                 "K6_SYSTEM_TAGS": "status,method,scenario,check,expected_response"})
                    runs[t] = (proc, script, False)
                    started.append(proc)
            except OSError:
                for proc in started:
                    proc.terminate()
                return self.reply(500, {"message": "k6 실행에 실패했습니다."})
        elif self.path == "/stop":
            for t in selected:
                if t in runs:
                    proc, script, stopped = runs[t]
                    if proc.poll() is None and not stopped:
                        proc.send_signal(signal.SIGINT)
                        runs[t] = (proc, script, True)
        else:
            return self.reply(404, {})
        self.reply(200, snapshot())


HTTPServer(("0.0.0.0", 8090), Handler).serve_forever()

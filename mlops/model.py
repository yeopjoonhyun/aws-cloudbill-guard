"""CloudBill Guard: rolling one-sided cost anomaly detector, KServe V1 REST."""
import json
import os
import statistics
import time
from collections import Counter
from http.server import BaseHTTPRequestHandler
from socketserver import TCPServer as HTTPServer

VERSION = os.getenv("MODEL_VERSION", "v1")
if VERSION not in ("v1", "v2", "v3"):
    raise ValueError("unsupported MODEL_VERSION")
PATH = "/v1/models/cloudbill:predict"
BUCKETS = (.001, .005, .01, .025, .05, .1, .25, .5, 1, 2, 5, 10)
counts = Counter()
elapsed = 0.0


V3_MULTIPLIER = 2.5


def median_alert(center, today, multiplier):
    return today >= multiplier * center and today - center >= .5


def predict(row, version):
    if not isinstance(row, list) or len(row) != 8 or any(
        type(x) not in (int, float) or not 0 <= x <= 1e12 for x in row
    ):
        raise ValueError("expected eight daily USD amounts")
    history, today = row[:-1], row[-1]
    if version == "v3":
        center = statistics.median(history)
        # Ratio of the observed increase to the required increase, not a z-score.
        score = (today - center) / max((V3_MULTIPLIER - 1) * center, .5)
        return dict(baseline=center, score=score, anomaly=median_alert(center, today, V3_MULTIPLIER))
    if version == "v1":
        center = statistics.mean(history)
        scale = statistics.pstdev(history)
    elif version == "v2":
        center = statistics.median(history)
        scale = 1.4826 * statistics.median(abs(x-center) for x in history)
    else:
        raise ValueError("unknown version")
    score = (today-center) / max(scale, 0.05 * center, 0.1)
    return dict(baseline=center, score=score, anomaly=score >= 3 and today-center >= .5)


def metrics():
    label = f'version="{VERSION}"'
    h = "cloudbill_inference_seconds"
    lines = [f"# TYPE {h} histogram"]
    for b in BUCKETS:
        lines.append(f'{h}_bucket{{{label},le="{b}"}} {counts[b]}')
    lines.extend([f'{h}_bucket{{{label},le="+Inf"}} {counts["ok"]}',
                  f'{h}_sum{{{label}}} {elapsed}', f'{h}_count{{{label}}} {counts["ok"]}',
                  '# TYPE cloudbill_rejected_total counter',
                  f'cloudbill_rejected_total{{{label}}} {counts["bad"]}'])
    return ("\n".join(lines)+"\n").encode()


class Handler(BaseHTTPRequestHandler):
    timeout = 10

    def reply(self, code, data):
        raw = isinstance(data, bytes)
        body = data if raw else json.dumps(data).encode()
        self.send_response(code)
        self.send_header("Content-Type", "text/plain; version=0.0.4" if raw else "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/metrics":
            return self.reply(200, metrics())
        if self.path in ("/", "/v1/models/cloudbill", "/healthz"):
            return self.reply(200, dict(ready=True, version=VERSION))
        self.reply(404, {})

    def do_POST(self):
        global elapsed
        if self.path != PATH:
            return self.reply(404, {})
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if not 0 < size <= 65536:
                raise ValueError
            rows = json.loads(self.rfile.read(size))["instances"]
            if not isinstance(rows, list) or not 1 <= len(rows) <= 256:
                raise ValueError
            start = time.perf_counter()
            predictions = [predict(row, VERSION) for row in rows]
            dt = time.perf_counter()-start
        except (ValueError, TypeError, KeyError, RecursionError):
            counts["bad"] += 1
            return self.reply(400, {"error": "expected 1..256 windows of 8 nonnegative USD amounts"})
        elapsed += dt
        counts["ok"] += 1
        for b in BUCKETS:
            counts[b] += int(dt <= b)
        self.reply(200, dict(version=VERSION, predictions=predictions))


if __name__ == "__main__":
    HTTPServer((os.getenv("BIND", "127.0.0.1"), int(os.getenv("PORT", "8080"))), Handler).serve_forever()

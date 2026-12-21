"""Compare every v3 holdout decision with an explicitly forwarded local KServe service."""
import csv
from http.client import HTTPConnection
import json
from pathlib import Path
import sys
from subprocess import run
from tempfile import TemporaryDirectory

from evaluate import ROOT, keyed_windows, predict, read_rows


def serve(port, rows):
    conn = HTTPConnection("127.0.0.1", port, timeout=15)
    try:
        conn.request("POST", "/v1/models/cloudbill:predict",
                     json.dumps({"instances": rows}), {"Content-Type": "application/json"})
        response = conn.getresponse()
        data = json.load(response)
        if response.status != 200 or data.get("version") != "v3":
            raise RuntimeError("Expected HTTP 200 and v3")
        return [p["anomaly"] for p in data["predictions"]]
    finally:
        conn.close()


def replay(port):
    with TemporaryDirectory() as tmp:
        generator = ROOT / "src/main/java/com/cloudbillguard/fakedata/FakeDataGenerator.java"
        run(["javac", "-d", tmp, str(generator), str(Path(__file__).with_name("Generate.java"))], check=True)
        run(["java", "-cp", tmp, "Generate", tmp, "201"], check=True, stdout=sys.stderr)
        writer = csv.writer(sys.stdout, lineterminator="\n")
        writer.writerow(["seed", "version", "http_200", "windows", "alerts", "mismatches"])
        for seed in range(201, 251):
            samples = [row for _, row in keyed_windows(read_rows(Path(tmp), "cur", seed))]
            alerts = batches = 0
            for i in range(0, len(samples), 256):
                batch = samples[i:i + 256]
                actual = serve(port, batch)
                expected = [predict(row, "v3")["anomaly"] for row in batch]
                if actual != expected:
                    raise RuntimeError(f"Mismatch at seed {seed}, batch offset {i}")
                batches += 1
                alerts += sum(actual)
            writer.writerow([seed, "v3", batches, len(samples), alerts, 0])


if __name__ == "__main__":
    replay(int(sys.argv[1]))

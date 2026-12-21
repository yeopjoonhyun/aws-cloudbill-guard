"""Read the same instantaneous PromQL values as the local Grafana dashboard."""
import json
from pathlib import Path
import subprocess
from urllib.parse import quote

dashboard = json.loads((Path(__file__).resolve().parents[1]/"llmops/monitoring/llm.json").read_text())
url = "/api/v1/namespaces/monitoring/services/http:lab-kube-prometheus-stack-prometheus:9090/proxy/api/v1/query?query="
for panel in dashboard["panels"]:
    query = panel["targets"][0]["expr"]
    raw = subprocess.check_output(["kubectl","--context","colima-cloudbill","get","--raw",url+quote(query)])
    rows = json.loads(raw)["data"]["result"]
    print(panel["title"], " | ".join(
        f'{r["metric"].get("pod","")[-5:]} {float(r["value"][1]):.3f}' for r in rows) or "수집 대기")

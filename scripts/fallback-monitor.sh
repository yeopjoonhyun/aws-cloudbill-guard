#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
k=(kubectl --context colima-cloudbill -n cloudbill-lab)
mkdir -p data/fallback-metrics
python3 - <<'PY' | "${k[@]}" apply -f -
import json, pathlib
template = pathlib.Path('llmops/fallback/exporter.yaml.in').read_text()
print(template.replace('__METRICS_DIR__', json.dumps(str(pathlib.Path('data/fallback-metrics').resolve()))))
PY
"${k[@]}" create configmap cloudbill-fallback-dashboard --from-file=llmops/fallback/fallback.json --dry-run=client -o yaml |
  kubectl label --local -f - grafana_dashboard=1 -o yaml | "${k[@]}" apply -f -
"${k[@]}" rollout status deployment/cloudbill-fallback --timeout=90s
kubectl --context colima-cloudbill -n monitoring apply -f llmops/fallback/alerts.yaml

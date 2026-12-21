#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
cluster=(kubectl --context colima-cloudbill -n cloudbill-lab)
case "${1:-check}" in
  deploy)
    model="$PWD/data/models/qwen05.gguf"
    echo "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db  $model" | shasum -a 256 -c -
    python3 - "$model" <<'PY' | "${cluster[@]}" apply -f -
import json,sys
print(open("llmops/qwen.yaml.in").read().replace('"__MODEL_FILE__"',json.dumps(sys.argv[1])))
PY
    ;;
  check) ;;
  *) echo "usage: $0 [deploy|check]"; exit 2 ;;
esac
"${cluster[@]}" wait --for=condition=Ready isvc/cloudbill-llm --timeout=180s
log=$(mktemp)
"${cluster[@]}" port-forward --address 127.0.0.1 svc/cloudbill-llm-predictor 18083:80 >"$log" 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; unlink "$log"' EXIT
for i in {1..40}; do
  if ! kill -0 "$pid" 2>/dev/null; then cat "$log"; exit 1; fi
  if grep -q 'Forwarding from' "$log" && curl -fs --max-time 2 http://127.0.0.1:18083/health; then
    echo
    ./gradlew -q localDemo --args=--kserve
    exit 0
  fi
  sleep 0.5
done
cat "$log"
exit 1

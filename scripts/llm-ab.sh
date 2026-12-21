#!/usr/bin/env bash
# 운영 0.5B(cloudbill-llm)와 실험용 1.5B(cloudbill-llm-15)를 같은 클러스터에서 compareLocal로 비교한다.
#   ./scripts/llm-ab.sh deploy    1.5B InferenceService 생성 (GitOps 밖 실험용)
#   ./scripts/llm-ab.sh compare   두 모델에 같은 사례를 번갈아 보내고 자원 사용량 출력
#   ./scripts/llm-ab.sh delete    1.5B 삭제
set -euo pipefail
cd "$(dirname "$0")/.."
lab=(kubectl --context colima-cloudbill -n cloudbill-lab)
case ${1:-compare} in
  deploy)
    model="$PWD/data/models/qwen15.gguf"
    echo "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e  $model" | shasum -a 256 -c -
    # 0.5B 매니페스트를 이름과 모델 경로만 바꿔 쓴다. compareLocal이 /v1/models의 파일 이름으로 모델을 확인한다
    python3 - "$model" <<'PY' | "${lab[@]}" apply -f -
import json, sys
s = open("llmops/qwen.yaml.in").read()
s = s.replace("name: cloudbill-llm\n", "name: cloudbill-llm-15\n", 1).replace("/model.gguf", "/model15.gguf")
print(s.replace('"__MODEL_FILE__"', json.dumps(sys.argv[1])))
PY
    "${lab[@]}" wait --for=condition=Ready isvc/cloudbill-llm-15 --timeout=300s
    exit ;;
  delete) "${lab[@]}" delete isvc cloudbill-llm-15; exit ;;
  compare) ;;
  *) echo "사용법: $0 [deploy|compare|delete]" >&2; exit 2 ;;
esac
log=$(mktemp)
pids=()
trap 'kill "${pids[@]}" 2>/dev/null || true; wait 2>/dev/null || true; unlink "$log"' EXIT
"${lab[@]}" port-forward --address 127.0.0.1 svc/cloudbill-llm-predictor 18080:80 >>"$log" 2>&1 & pids+=($!)
"${lab[@]}" port-forward --address 127.0.0.1 svc/cloudbill-llm-15-predictor 18081:80 >>"$log" 2>&1 & pids+=($!)
for i in {1..40}; do
    if curl -fs --max-time 2 http://127.0.0.1:18080/health >/dev/null && curl -fs --max-time 2 http://127.0.0.1:18081/health >/dev/null; then break; fi
    if [[ $i == 40 ]]; then cat "$log"; exit 1; fi
    sleep 0.5
done
./gradlew -q compareLocal
echo
"${lab[@]}" top pods -l 'serving.kserve.io/inferenceservice in (cloudbill-llm,cloudbill-llm-15)'

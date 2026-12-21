#!/usr/bin/env bash
# OpenTelemetry agent를 붙여 실행하고, Tempo에 저장된 trace를 단계별로 출력한다.
#   ./scripts/llm-trace.sh       localDemo: KServe LLM 호출 1건
#   ./scripts/llm-trace.sh sql   local-sql-demo: MySQL 조회 → KServe LLM 요약 → 검증 (KServe를 18080으로 연결)
set -euo pipefail
cd "$(dirname "$0")/.."
case "${1:-demo}" in
    demo) port=18083 root=LocalSummary.main methods='com.cloudbillguard.ai.LocalSummary[main,request,validate]' run=(./gradlew -q localDemo --args=--kserve) ;;
    sql)  port=18080 root=AiSummary.run methods='com.cloudbillguard.ai.AiSummary[run];com.cloudbillguard.ai.LocalSummary[request,validate]' run=(./scripts/local-sql-demo.sh) ;;
    *) echo "사용법: $0 [demo|sql]" >&2; exit 2 ;;
esac
agent="$PWD/../work/otel/opentelemetry-javaagent-2.34.0.jar"
echo "da44154cea128257779c8a782b9651fd7c0c6aa177cd3810f9a867ac8509555d  $agent" | shasum -a 256 -c - >/dev/null
k=(kubectl --context colima-cloudbill)
log=$(mktemp)
"${k[@]}" -n cloudbill-lab port-forward --address 127.0.0.1 svc/cloudbill-llm-predictor "$port:80" >>"$log" 2>&1 & llm=$!
"${k[@]}" -n monitoring port-forward --address 127.0.0.1 svc/tempo 14318:4318 13200:3200 >>"$log" 2>&1 & tempo=$!
trap 'kill "$llm" "$tempo" 2>/dev/null || true; wait 2>/dev/null || true; unlink "$log"' EXIT
for i in {1..40}; do
    if curl -fs --max-time 2 "http://127.0.0.1:$port/health" >/dev/null && curl -fs --max-time 2 http://127.0.0.1:13200/ready >/dev/null; then break; fi
    if [[ $i == 40 ]]; then cat "$log"; exit 1; fi
    sleep 0.5
done

start=$(date +%s)
OTEL_JAVAAGENT="$agent" OTEL_SERVICE_NAME=cloudbill-guard \
OTEL_EXPORTER_OTLP_ENDPOINT=http://127.0.0.1:14318 \
OTEL_METRICS_EXPORTER=none OTEL_LOGS_EXPORTER=none \
OTEL_INSTRUMENTATION_METHODS_INCLUDE="$methods" \
"${run[@]}"

# Tempo가 받은 trace 중 이번 실행에서 $root로 시작한 것을 찾아 시작 순서대로 출력한다 (저장까지 몇 초 걸릴 수 있음)
for i in {1..20}; do
    id=$(curl -fs "http://127.0.0.1:13200/api/search?tags=service.name%3Dcloudbill-guard&start=$start&end=$(($(date +%s) + 60))&limit=50" \
        | python3 -c '
import json, sys
mine = [t for t in json.load(sys.stdin).get("traces") or [] 
        if int(t["startTimeUnixNano"]) >= int(sys.argv[1]) * 10**9 and t.get("rootTraceName") == sys.argv[2]]
print(max(mine, key=lambda t: int(t["startTimeUnixNano"]))["traceID"] if mine else "")' "$start" "$root" 2>/dev/null || true)
    if [[ -n "$id" ]]; then break; fi
    if [[ $i == 20 ]]; then echo "Tempo에서 trace를 찾지 못함" >&2; exit 1; fi
    sleep 2
done
curl -fs "http://127.0.0.1:13200/api/v2/traces/$id" | python3 -c '
import json, sys
spans = [s for r in json.load(sys.stdin)["trace"]["resourceSpans"] for ss in r["scopeSpans"] for s in ss["spans"]]
t0 = min(int(s["startTimeUnixNano"]) for s in spans)
print(f"\ntrace {sys.argv[1]}  span {len(spans)}개")
for s in sorted(spans, key=lambda s: int(s["startTimeUnixNano"])):
    start = (int(s["startTimeUnixNano"]) - t0) / 1e6
    took = (int(s["endTimeUnixNano"]) - int(s["startTimeUnixNano"])) / 1e6
    name = s["name"]
    print(f"  +{start:7.1f}ms  {took:8.1f}ms  {name}")
' "$id"
echo "Grafana: http://127.0.0.1:13031/explore 에서 데이터 소스 Tempo를 고르고 위 trace ID를 붙여넣기"

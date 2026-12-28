#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mon() { kubectl --context colima-cloudbill -n monitoring "$@"; }
lab() { kubectl --context colima-cloudbill -n cloudbill-lab "$@"; }
logs() { mon logs deploy/cloudbill-notify --tail=100 | grep -E '^(firing|resolved) ' || true; }
alert=CloudBillLLMDrill
trigger=llm-alert-drill
case ${1:-status} in
 status) mon get alertmanager cloudbill; logs; exit ;;
 demo) ;;
 fallback) alert=CloudBillFallbackTest; trigger=fallback-alert-drill ;;
 *) echo "usage: $0 [status|demo|fallback]"; exit 2 ;;
esac
mon rollout status deploy/cloudbill-notify --timeout=60s
previous=$(logs | awk -v alert="$alert" '$2==alert{s=$1} END{print s}')
if [[ "$previous" == firing ]]; then echo "이전 실습 해제 대기 중"; exit 1; fi
since=$(date -u +%Y-%m-%dT%H:%M:%SZ)
lab create configmap "$trigger" --from-literal=demo=true
cleanup() { lab delete configmap "$trigger" --ignore-not-found; }
trap cleanup EXIT
wait_event() {
    for i in {1..60}; do
        line=$(mon logs deploy/cloudbill-notify --since-time="$since" | grep "^$1 $alert " | tail -1 || true)
        if [[ -n "$line" ]]; then echo "$line"; return; fi
        sleep 3
    done
    echo "$1 수신 시간 초과" >&2
    exit 1
}
wait_event firing
cleanup
trap - EXIT
wait_event resolved

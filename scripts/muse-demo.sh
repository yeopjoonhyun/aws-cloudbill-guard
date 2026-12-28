#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
model="${MUSE_GGUF:-$HOME/Models/muse-bench/Muse-Glimmer-1.5-30B-INT4-Q4_K.gguf}"
case "${1:-auto}" in
    auto) exec ./scripts/local-sql-demo.sh auto ;;
    sql) command_to_run=(./scripts/local-sql-demo.sh muse) ;;
    sample) command_to_run=(./gradlew -q localDemo --args=--muse) ;;
    cases) command_to_run=(./gradlew -q summaryCases --args=18085) ;;
    *) echo "사용법: $0 [auto|sql|sample|cases]" >&2; exit 2 ;;
esac
[[ -r "$model" ]] || { echo "GGUF 파일 확인: $model" >&2; exit 1; }
if curl -sS --max-time 2 http://127.0.0.1:18085/health >/dev/null 2>&1; then
    echo '18085 포트 사용 중. 기존 Muse 서버를 쓰려면 ./scripts/local-sql-demo.sh muse 실행' >&2
    exit 1
fi
mkdir -p build
llama-server -m "$model" --host 127.0.0.1 --port 18085 -c 4096 -np 1 -ngl 99 --reasoning-budget 0 >build/muse-server.log 2>&1 &
pid=$!
cleanup() {
    kill "$pid" 2>/dev/null || true
    wait "$pid" 2>/dev/null || true
}
trap cleanup EXIT
for i in {1..120}; do
    kill -0 "$pid" 2>/dev/null || break
    if curl -fs --max-time 2 http://127.0.0.1:18085/health >/dev/null; then
        "${command_to_run[@]}"
        exit 0
    fi
    sleep 1
done
tail -20 build/muse-server.log >&2
exit 1

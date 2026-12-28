#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# Read only the database password from the project's setup-local-db.sh format.
config=.env
if [[ -f data/local-db-path ]]; then
    IFS= read -r config < data/local-db-path
fi
if [[ -z "${DB_PASSWORD:-}" && -r "$config" ]]; then
    DB_PASSWORD=$(sed -n 's/^DB_PASSWORD=//p' "$config")
fi
export DB_PASSWORD="${DB_PASSWORD:?DB_PASSWORD 또는 프로젝트 DB 설정 파일이 필요합니다}"
export DB_USERNAME=cloudbill DB_URL='jdbc:mysql://localhost:3306/cloudbill'
export SPRING_SQL_INIT_MODE=never
unset ANTHROPIC_API_KEY
args='ai-summary --month 2026-11 --model local'
case "${1:-run}" in
    auto) args="${args%local}auto" ;;
    muse) args="${args%local}muse"; curl -fsS --max-time 5 http://127.0.0.1:18085/health; echo ;;
    muse-replay) args="${args%local}muse --from data/reports/ai-raw-2026-11-muse.json" ;;
    run) curl -fsS --max-time 5 http://127.0.0.1:18080/health; echo ;;
    replay) args+=' --from data/reports/ai-raw-2026-11-local.json' ;;
    *) echo "사용법: $0 [auto|run|replay|muse|muse-replay]" >&2; exit 2 ;;
esac
exec ./gradlew -q bootRun --args="$args"

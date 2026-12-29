#!/bin/bash
# 확인: check.sh docker|disk   고쳐졌으면 종료 코드 0
set -euo pipefail
case "${1:-}" in
  docker)
    systemctl is-active docker
    cloudbill validate # 앱이 RDS까지 붙어 실제로 도는지
    ;;
  disk)
    used=$(df --output=pcent / | tail -1 | tr -dc 0-9)
    echo "디스크 ${used}%"
    [ "$used" -lt 80 ]
    docker image inspect cloudbill-guard:latest > /dev/null # 앱 이미지가 지워지지 않았는지
    ;;
  *) echo "docker 또는 disk를 지정한다" >&2; exit 2 ;;
esac

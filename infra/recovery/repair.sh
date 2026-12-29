#!/bin/bash
# 고치기: repair.sh docker|disk
# 앱은 실행할 때만 컨테이너가 떠서, "안 쓰는 이미지 전부 삭제"(prune -a)나 볼륨 삭제는 하지 않는다.
# 그렇게 하면 앱 이미지와 cloudbill-data가 지워진다.
set -euo pipefail
case "${1:-}" in
  docker)
    systemctl reset-failed docker.service docker.socket || true
    systemctl start docker.socket docker.service
    ;;
  disk)
    docker image prune -f  # 이름 없는 이미지만
    docker builder prune -f # 빌드 캐시
    journalctl --vacuum-size=50M
    dnf clean all
    ;;
  *) echo "docker 또는 disk를 지정한다" >&2; exit 2 ;;
esac

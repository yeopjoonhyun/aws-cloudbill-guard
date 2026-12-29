#!/bin/bash
# EC2 안에서 고장을 낸다. scripts/recovery-lab.py가 SSM으로 보낸다. 실습 서버에서만 쓴다.
#   docker | disk             고칠 수 있는 고장
#   docker-stuck | disk-stuck 자동으로 못 고치는 고장 (사람에게 알림이 오는지 볼 때)
#   reset                     고장 흔적을 치우고 정상으로 돌린다
# 마지막 줄에 고장이 난 시각(초)을 출력하고, 정상으로 돌아온 시각을 5초마다 살펴 /run/cloudbill-healthy에 적는다.
set -euo pipefail

# PC에서 실수로 실행하지 않게: Terraform이 만든 실습 서버에만 이 명령이 있다
[[ -x /usr/local/bin/cloudbill-deploy ]] || { echo "실습 서버가 아니다" >&2; exit 2; }

fill_mb() { # 디스크를 92%까지 채우는 데 필요한 MB
  df -Pm / | awk 'NR==2 {need = int(($3 + $4) * 0.92 - $3); if (need <= 0) exit 1; print need}'
}

case "${1:-}" in
  docker) systemctl stop docker.socket docker.service ;; # socket을 남기면 다음 docker 명령 때 저절로 켜진다
  docker-stuck)
    systemctl stop docker.socket docker.service
    systemctl mask --runtime docker.socket docker.service
    ;;
  disk) # 이름 없는 이미지로 채운다: 배포를 되풀이할 때 쌓이는 것과 같은 종류
    mb=$(fill_mb)
    printf 'FROM cloudbill-guard:latest\nUSER root\nRUN fallocate -l %sM /filler\n' "$mb" | docker build -q -
    ;;
  disk-stuck) # 복구 절차가 지우지 않는 일반 파일
    mb=$(fill_mb)
    fallocate -l "${mb}M" /var/tmp/cloudbill-fill
    ;;
  reset)
    systemctl stop cloudbill-probe 2> /dev/null || true
    systemctl unmask --runtime docker.socket docker.service
    systemctl start docker.socket docker.service
    rm -f /var/tmp/cloudbill-fill
    docker image prune -f
    exit
    ;;
  *) echo "고장 종류를 지정한다" >&2; exit 2 ;;
esac

case $1 in
  docker*) ok='systemctl is-active -q docker' ;;
  disk*) ok='[ "$(df --output=pcent / | tail -1 | tr -dc 0-9)" -lt 80 ]' ;;
esac
if bash -c "$ok"; then echo "고장이 나지 않았다" >&2; exit 1; fi
systemctl stop cloudbill-probe 2> /dev/null || true
: > /run/cloudbill-healthy
systemd-run -q --collect --unit=cloudbill-probe bash -c "until $ok; do sleep 5; done; date +%s > /run/cloudbill-healthy"
date +%s

#!/bin/bash
# EC2에 "이 커밋으로 배포해"를 SSM으로 보내고 끝날 때까지 기다린다. CI의 deploy 작업이 부른다.
#   scripts/deploy.sh <EC2 인스턴스 ID> <커밋>
# EC2 안의 cloudbill-deploy가 코드를 받아 Docker 이미지를 만든다 (infra/main.tf의 user_data).
set -euo pipefail
instance=$1
sha=$2
[[ $sha =~ ^[0-9a-f]{7,40}$ ]] || { echo "커밋 값이 이상하다: $sha" >&2; exit 2; }

id=$(aws ssm send-command --instance-ids "$instance" --document-name AWS-RunShellScript \
  --comment "deploy $sha" --parameters "commands=[\"cloudbill-deploy $sha\"]" \
  --query Command.CommandId --output text)
echo "SSM 명령 $id 보냄. 빌드를 기다린다 (최대 20분)"

for _ in $(seq 120); do
  sleep 10
  status=$(aws ssm get-command-invocation --command-id "$id" --instance-id "$instance" \
    --query Status --output text 2>/dev/null || echo Pending)
  case $status in
    Pending|InProgress|Delayed) continue ;;
  esac
  aws ssm get-command-invocation --command-id "$id" --instance-id "$instance" \
    --query '[StandardOutputContent, StandardErrorContent]' --output text | tail -20
  echo "결과: $status"
  [[ $status == Success ]]
  exit
done
echo "20분 안에 끝나지 않았다" >&2
exit 1

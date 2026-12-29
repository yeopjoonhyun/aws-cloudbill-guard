#!/bin/bash
# terraform destroy 뒤에 돈이 나가거나 남기 쉬운 자원이 0개인지 확인한다. 하나라도 있으면 종료 코드 1.
#   scripts/aws-leftovers.sh
# 조회만 한다 (아무것도 만들거나 지우지 않는다). 리전은 시드니.
set -uo pipefail
export AWS_REGION=ap-southeast-2
left=0

check() { # check <이름> <aws 명령...>   명령은 남은 항목을 한 줄에 하나씩 출력한다
  local name=$1; shift
  local out
  if ! out=$("$@" 2>&1); then
    echo "?? $name: 조회 실패 - $out"; left=1; return
  fi
  out=$(printf '%s' "$out" | tr '\t' '\n' | grep -v -e '^None$' -e '^$')
  if [[ -z $out ]]; then
    echo "0  $name"
  else
    echo "$(printf '%s\n' "$out" | wc -l | tr -d ' ')  $name: $(printf '%s' "$out" | tr '\n' ' ')"
    left=1
  fi
}

check "Project 태그가 붙은 자원" aws resourcegroupstaggingapi get-resources \
  --tag-filters Key=Project,Values=cloudbill-guard --query 'ResourceTagMappingList[].ResourceARN' --output text
check "EC2 (종료되지 않은 것)" aws ec2 describe-instances \
  --filters Name=instance-state-name,Values=pending,running,stopping,stopped \
  --query 'Reservations[].Instances[].InstanceId' --output text
check "EBS 디스크" aws ec2 describe-volumes --query 'Volumes[].VolumeId' --output text
check "고정 IP" aws ec2 describe-addresses --query 'Addresses[].PublicIp' --output text
check "NAT 게이트웨이" aws ec2 describe-nat-gateways \
  --filter Name=state,Values=pending,available --query 'NatGateways[].NatGatewayId' --output text
check "로드밸런서" aws elbv2 describe-load-balancers --query 'LoadBalancers[].LoadBalancerName' --output text
check "RDS" aws rds describe-db-instances --query 'DBInstances[].DBInstanceIdentifier' --output text
check "RDS 수동 스냅숏" aws rds describe-db-snapshots --snapshot-type manual \
  --query 'DBSnapshots[].DBSnapshotIdentifier' --output text
check "RDS 비밀번호 금고 (Secrets Manager)" aws secretsmanager list-secrets \
  --query "SecretList[?starts_with(Name, 'rds!')].Name" --output text
check "로그 그룹 /cloudbill-guard" aws logs describe-log-groups \
  --log-group-name-prefix /cloudbill-guard --query 'logGroups[].logGroupName' --output text
check "SNS 주제" aws sns list-topics --query "Topics[?contains(TopicArn, 'cloudbill')].TopicArn" --output text
check "IAM 역할 cloudbill-*" aws iam list-roles --query "Roles[?starts_with(RoleName, 'cloudbill-')].RoleName" --output text

check "경보 cloudbill-*" aws cloudwatch describe-alarms --alarm-name-prefix cloudbill- --query 'MetricAlarms[].AlarmName' --output text
check "EventBridge 규칙 cloudbill-*" aws events list-rules --name-prefix cloudbill- --query 'Rules[].Name' --output text
check "복구 문서 cloudbill-recover" aws ssm list-documents \
  --filters Key=Owner,Values=Self Key=Name,Values=cloudbill-recover --query 'DocumentIdentifiers[].Name' --output text

if (( left )); then echo "남은 자원이 있다. 위 목록을 확인한다"; exit 1; fi
echo "모두 0개"

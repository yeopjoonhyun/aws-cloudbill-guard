#!/bin/bash
# EC2에 CloudWatch Agent를 설치하고 디스크 사용률과 Docker 프로세스 수를 1분마다 보낸다
set -euo pipefail
cloud-init status --wait > /dev/null # 첫 부팅 설치와 겹치지 않게 기다린다
dnf install -y -q amazon-cloudwatch-agent
conf=/opt/aws/amazon-cloudwatch-agent/etc/cloudbill.json
# aggregation_dimensions: 경보가 서버 번호 하나로 지표를 찾을 수 있게 묶는다
cat > "$conf" <<'JSON'
{
  "agent": { "metrics_collection_interval": 60 },
  "metrics": {
    "namespace": "CloudbillGuard/Host",
    "force_flush_interval": 5,
    "append_dimensions": { "InstanceId": "${aws:InstanceId}" },
    "aggregation_dimensions": [["InstanceId"]],
    "metrics_collected": {
      "disk": { "resources": ["/"], "measurement": ["used_percent"], "drop_device": true },
      "procstat": [{ "exe": "dockerd", "measurement": ["pid_count"] }]
    }
  }
}
JSON
/opt/aws/amazon-cloudwatch-agent/bin/amazon-cloudwatch-agent-ctl -a fetch-config -m ec2 -s -c "file:$conf"
systemctl is-active amazon-cloudwatch-agent

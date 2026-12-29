# 서버 자동 복구 실습

아직 AWS에서 돌리지 않았다. 아래는 순서이고, 결과는 실험 뒤 `results.csv`와 이 문서에 적는다.

## 구조

```text
CloudWatch Agent → cloudbill-docker-fault / cloudbill-disk-fault 경보
  ├─ SNS 메일, cloudbill-watch → Slack
  └─ EventBridge → Systems Manager Automation (cloudbill-recover)
        고치기(repair.sh) → 확인(check.sh) → 실패하면 메일과 Slack
고장이 10분 이어지면 cloudbill-*-stuck 예비 경보
```

| 고장 | 경보 기준 | 자동으로 하는 일 | 성공 기준 |
|---|---|---|---|
| Docker 중지 | `dockerd` 프로세스 없음 또는 값이 안 옴, 2분 | Docker 다시 켜기 | `cloudbill validate` 성공 |
| 디스크 부족 | 사용률 85% 이상, 2분 | 이름 없는 이미지, 빌드 캐시, 오래된 시스템 로그 삭제 | 80% 미만이고 앱 이미지가 남아 있음 |

서버 재부팅, 앱 이미지 삭제, `cloudbill-data` 삭제는 자동으로 하지 않는다. 복구는 경보 한 번에 한 번만 실행된다.

## 순서

apply부터 요금이 나온다. 만든 날 안에 지운다.

1. Slack 문구를 `cloudbill-watch`에 반영한다.

```bash
aws cloudformation update-stack --region ap-southeast-2 --stack-name cloudbill-watch \
  --capabilities CAPABILITY_IAM --template-body file://monitoring/aws/watch.yaml
```

2. 기존 구성만 만들고 앱을 준비한다.

```bash
terraform -chdir=infra apply -var recovery_stage=off
scripts/deploy.sh "$(terraform -chdir=infra output -raw instance_id)" "$(git rev-parse origin/main)"
```

서버에 접속해 `sudo cloudbill fake-data --seed 42`, `sudo cloudbill load-fake --seed 42`를 실행한다.

3. 지금 경보가 놓치는지 본다.

```bash
python3 scripts/recovery_lab.py baseline docker
python3 scripts/recovery_lab.py baseline disk
```

4. `apply -var recovery_stage=watch` 뒤 `manual docker`, `manual disk`를 3회씩 한다.
5. `apply -var recovery_stage=auto` 뒤 `auto docker`, `auto disk`를 3회씩, `stuck docker`, `stuck disk`를 1회씩 한다.
6. `python3 scripts/recovery_lab.py summary`로 표를 만든다.
7. 지운다.

```bash
terraform -chdir=infra plan -destroy -var recovery_stage=auto
terraform -chdir=infra destroy -var recovery_stage=auto
scripts/aws-leftovers.sh   # cloudbill-watch의 자원만 남아야 한다
```

## 재는 법과 한계

- 감지 시간은 고장 시각부터 경보 시각까지, 복구 시간은 경보 시각부터 정상으로 돌아온 시각까지다. 정상 여부는 서버 안에서 5초마다 살핀다.
- 수동과 자동은 같은 경보를 쓰므로 감지 시간은 비슷해야 한다.
- 수동은 사람이 미리 기다리다가 고친다. 실제보다 빠르게 나온다.
- 고장마다 3회뿐이라 일반적인 성능으로 볼 수 없다.

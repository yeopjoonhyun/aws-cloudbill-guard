# 배포 순서표와 시연 대본 (12/27 ~ 12/28)

EC2 안의 명령은 2026-12-23에 로컬 ARM 컨테이너와 임시 MySQL 8.4로 미리 돌려 봤다 (AI가 실행). AWS에서의 동작은 12/27에 확인한다.

## 12/27 Terraform 실습 환경

12/25에 중복 CloudFormation 예약을 제거했다. Terraform 상태는 이 저장소의 infra 폴더에 있다. 12/27에는 GitHub main의 `3f2e5cc`를 SSM으로 직접 배포한다. 기존 예약 시각과 자동 삭제 알림은 적용되지 않는다.

```bash
export AWS_REGION=ap-southeast-2
aws ssm start-session --target "$(terraform -chdir=infra output -raw instance_id)"
```

SSM 문서 `CloudBillLive20261227` 버전 2가 시드 42의 가상 데이터로 채점하고 11월 리포트를 생성한다. 아래 명령은 수동 재현용이다. 검증 중 중복 실행하면 데이터가 바뀐다.

EC2에서 아래 명령을 실행한다. 첫 결과가 `status: done`인지 확인한다.

```bash
sudo cloud-init status --wait
sudo cloudbill fake-data --seed 42
sudo cloudbill load-fake --seed 42
sudo cloudbill validate
sudo cloudbill report --month 2026-11
sudo cloudbill score --seeds 42
```

기대값: 적재 11,143행, 발견 70건(A1 3, R0 3, R1 20, R2 10, R3 15, R4 15, R5 4), `score`의 모든 규칙 100%·오탐 0. 시간은 RDS가 네트워크 너머에 있어 로컬보다 길 수 있다.

경보를 시험한다. 없는 명령을 주면 앱이 `Application run failed`를 남기고 끝난다. Slack 알림이 올 때까지 몇 분 걸릴 수 있다.

```bash
sudo cloudbill fail-test
```

## 12/28: 영상 (약 2분 30초)

녹화 전에 알림을 끄고 글자를 키운다. **AWS 계정 번호, 메일 주소, 역할 ARN이 보이는 화면은 찍지 않거나 가린다.** 배포와 Slack 알림은 기다리는 시간이 길어 따로 찍어 이어 붙인다.

| 시간 | 화면 | 말할 내용 |
|---|---|---|
| 0:00~0:20 | README 첫 화면 | "클라우드 청구 데이터의 정산 오류와 비용 급증을 찾는 배치 앱입니다. 데이터는 모두 가짜이고, 심어 둔 오류의 정답지로 채점합니다." |
| 0:20~0:40 | 아키텍처 그림 | "EC2가 앱을 실행하고 RDS에 저장합니다. EC2는 들어오는 포트를 열지 않았고, DB 비밀번호는 Secrets Manager에서 읽습니다." |
| 0:40~1:00 | Terraform과 Slack | "Terraform으로 인프라를 만들고 SSM으로 배포한 뒤 검증 결과를 Slack으로 보냅니다." |
| 1:00~1:30 | EC2에서 `load-fake`, `validate` | "약 1만 1천 행을 넣고 SQL 규칙 7개로 검사해 70건을 찾았습니다." |
| 1:30~1:50 | EC2에서 `score --seeds 42` | "정답지와 대조한 결과입니다. 오류를 심은 방식을 알고 만든 규칙이라 100%보다 오탐 0이 더 의미 있습니다." |
| 1:50~2:10 | `docs/sample-report-2026-11.md` | "월별 리포트는 청구 오류, 비용 급증, 배분 못 한 비용을 나눠 보여 줍니다." |
| 2:10~2:30 | `fail-test`와 Slack 알림 | "실행이 실패하면 CloudWatch가 로그를 보고 Slack으로 알립니다." |

## 12/28 영상과 결과를 저장한 후 직접 삭제

실습 DB는 최종 스냅샷 없이 삭제된다. Terraform이 관리하는 실습 자원만 삭제되는지 계획을 확인한다. 독립 모니터링 cloudbill-watch는 유지한다.

```bash
gh variable delete AWS_DEPLOY_ROLE_ARN
gh variable delete AWS_INSTANCE_ID
terraform -chdir=infra destroy
terraform -chdir=infra state list
./scripts/aws-leftovers.sh
```

# 배포 순서표와 시연 대본 (12/27 ~ 12/28)

EC2 안의 명령은 2026-12-23에 로컬 ARM 컨테이너와 임시 MySQL 8.4로 미리 돌려 봤다 (AI가 실행). AWS에서의 동작은 12/27에 확인한다.

## 12/27: 만들고 확인하기

저장소 루트에서 시작한다. `apply`부터 요금이 나온다.

```bash
cd infra
terraform plan
terraform apply
aws ssm start-session --region ap-southeast-2 --target "$(terraform output -raw instance_id)"
```

1. `plan`이 17개 생성, 변경·삭제 0개인지 본 뒤 `apply`를 실행한다.
2. AWS가 보낸 "Subscription Confirmation" 메일의 링크를 누른다. 누르지 않으면 경보 메일이 오지 않는다.
3. 마지막 줄로 EC2에 접속해 `sudo cloud-init status --wait`를 실행한다. `status: done`이 나와야 준비가 끝난 것이다. 그 전에 배포하면 `cloudbill-deploy`가 없어서 실패한다. `exit`로 나온다.
4. 저장소 변수를 넣어 CI 배포를 켠다 (`infra` 폴더에서).

```bash
gh variable set AWS_DEPLOY_ROLE_ARN --body "$(terraform output -raw deploy_role_arn)"
gh variable set AWS_INSTANCE_ID --body "$(terraform output -raw instance_id)"
```

5. main에 커밋을 하나 푸시하고, Actions의 `deploy`가 성공하는지 본다. 걸린 시간을 적어 둔다.
6. EC2에 다시 접속해 아래를 차례로 실행한다.

```bash
sudo cloudbill fake-data --seed 42
sudo cloudbill load-fake --seed 42
sudo cloudbill validate
sudo cloudbill report --month 2026-11
sudo cloudbill score --seeds 42
```

기대값: 적재 11,143행, 발견 70건(A1 3, R0 3, R1 20, R2 10, R3 15, R4 15, R5 4), `score`의 모든 규칙 100%·오탐 0. 시간은 RDS가 네트워크 너머에 있어 로컬보다 길 수 있다.

7. 경보를 시험한다. 없는 명령을 주면 앱이 `Application run failed`를 남기고 끝난다. 메일이 올 때까지 몇 분 걸릴 수 있다.

```bash
sudo cloudbill fail-test
```

## 12/28: 영상 (약 2분 30초)

녹화 전에 알림을 끄고 글자를 키운다. **AWS 계정 번호, 메일 주소, 역할 ARN이 보이는 화면은 찍지 않거나 가린다.** 배포와 경보 메일은 기다리는 시간이 길어 따로 찍어 이어 붙인다.

| 시간 | 화면 | 말할 내용 |
|---|---|---|
| 0:00~0:20 | README 첫 화면 | "클라우드 청구 데이터의 정산 오류와 비용 급증을 찾는 배치 앱입니다. 데이터는 모두 가짜이고, 심어 둔 오류의 정답지로 채점합니다." |
| 0:20~0:40 | 아키텍처 그림 | "EC2가 앱을 실행하고 RDS에 저장합니다. EC2는 들어오는 포트를 열지 않았고, DB 비밀번호는 Secrets Manager에서 읽습니다." |
| 0:40~1:00 | GitHub Actions 화면 | "테스트, 비밀값 검사, 이미지 빌드를 통과해야 배포됩니다. 저장된 AWS 키 없이 OIDC로 임시 권한을 받습니다." |
| 1:00~1:30 | EC2에서 `load-fake`, `validate` | "약 1만 1천 행을 넣고 SQL 규칙 7개로 검사해 70건을 찾았습니다." |
| 1:30~1:50 | EC2에서 `score --seeds 42` | "정답지와 대조한 결과입니다. 오류를 심은 방식을 알고 만든 규칙이라 100%보다 오탐 0이 더 의미 있습니다." |
| 1:50~2:10 | `docs/sample-report-2026-11.md` | "월별 리포트는 청구 오류, 비용 급증, 배분 못 한 비용을 나눠 보여 줍니다." |
| 2:10~2:30 | `fail-test`와 경보 메일 | "실행이 실패하면 CloudWatch가 로그를 보고 메일을 보냅니다. 촬영 후 리소스는 모두 지웠습니다." |

## 12/28: 지우기

영상이 제대로 저장됐는지 재생해 본 뒤 지운다. 저장소 루트에서 실행한다.

```bash
gh variable delete AWS_DEPLOY_ROLE_ARN
gh variable delete AWS_INSTANCE_ID
terraform -chdir=infra destroy
./scripts/aws-leftovers.sh
```

마지막 명령의 모든 항목이 0개여야 끝난 것이다.

# AWS CloudBill Guard

[![CI](https://github.com/yeopjoonhyun/aws-cloudbill-guard/actions/workflows/ci.yml/badge.svg)](https://github.com/yeopjoonhyun/aws-cloudbill-guard/actions/workflows/ci.yml)

CUR 2.0 형식의 **가짜 청구 데이터**를 MySQL에 적재하고, **SQL 검증 규칙 7개**로 정산 오류와 비용 급증을 찾습니다. 생성기가 데이터에 오류를 심고 **정답지**를 함께 남깁니다. 규칙이 찾은 것을 정답지와 대조해 탐지율과 오탐 수를 숫자로 잽니다.

## 한눈에 보기

| 확인할 내용 | 결과 | 기록 |
| --- | --- | --- |
| **모델 교체와 롤백** | Argo CD로 KServe의 Qwen 모델을 0.5B → 1.5B → 0.5B로 전환. 전환할 때마다 청구 금액 검증 통과 (직접 실행) | [전환 과정](docs/local-llm.md#phase-2-4--argo-cd로-모델-배포와-롤백) |
| **파드 교체 중 응답** | 복제본 2개 중 하나를 교체하며 보낸 추론 요청 **18/18 성공** (직접 실행) | [실행 결과](docs/local-llm.md#phase-2-3--복제본-두-개로-pod-교체-중-요청-확인) |
| **모델 크기 비교** | 0.5B와 1.5B의 검증 결과가 같고 1.5B가 1.85배 느려 0.5B 유지 | [비교 기록](docs/local-llm.md#phase-4-3--kserve에서-05b와-15b-비교) |
| **LLM 요약 검증** | 11월 급증 3건의 숫자를 SQL 값과 대조해 12/12 일치. 요청을 하나씩 보내던 방식에서 2건씩 Pod 2대로 나눠 3.26초 → 2.33초 | [병렬화 측정](docs/local-llm.md#phase-4-1--llm-요청-병렬화) |
| **LLM 요청 추적** | OpenTelemetry로 전체 시간의 95% 이상이 LLM 응답 대기임을 확인. 2건씩 동시에 보낼 때 Pod 1대 3.2초 → 2대 2.5초 (직접 실행) | [직접 측정](docs/local-llm.md#사용자-직접-측정-2026-12-23) |
| **지표·경보·추적** | Prometheus 수집, Alertmanager 경보, Tempo 추적 설정을 Argo CD로 관리 | [GitOps 구성](docs/local-llm.md#phase-4-2--모니터링-설정-gitops화) |
| **비용 급증 오탐** | 가상 데이터 50세트에서 v1 대비 v3의 일별 오탐 1,073건 → 170건(84.2% 감소). 급증 150건 중 첫날 탐지는 149건 → 143건이라 v1을 기본값으로 유지 | [v3 평가](docs/model-evaluation/v3.md) · [v1·v2 비교](docs/model-evaluation/README.md) |
| **통계 모델 서빙** | 로컬 K3s에서 v1 → v2 → v1 전환. 정상 요청 120건은 HTTP 200, 잘못된 입력 4건은 HTTP 400 | [KServe 검증](docs/kserve/README.md) · [실행 방법](mlops/README.md) |

> 청구 검증 앱은 12/27~12/28에 AWS(EC2 + RDS)에 배포해 [검증](docs/aws-validation-20261227.md)했고, 비용을 줄이려고 서버와 DB는 삭제했습니다. 지금은 로컬(Spring Boot + MySQL)에서 실행합니다.
>
> 결과물 예시: [11월 정산 리포트](docs/sample-report-2026-11.md), [11월 비용 급증 AI 요약과 검증 결과](docs/sample-ai-summary-2026-11.md) (가짜 데이터)

## 실측 결과

`score` 명령 하나로 다시 낼 수 있는 숫자입니다. 기준값을 정할 때 쓰지 않은 시드 41~60 (고객 계정 5개, 3개월, 시드당 약 1만 행)으로 측정했습니다.

| 규칙 | 찾은 수 / 심은 수 | 오탐 (20개 시드 합) |
| --- | --- | --- |
| R0~R5 정산 검증 6개 | **1,140 / 1,140** | **0** |
| A1 비용 급증 | **59 / 60** (98%) | 16 (시드당 0.8) |

R0~R5는 오류를 심은 방식을 알고 만든 규칙이라 탐지율 100%는 당연에 가깝습니다. 의미 있는 숫자는 **오탐 0**입니다. 사용 유형만 다른 같은 날 내역, 월중 단가 변경, 월중에 생기거나 사라지는 리소스처럼 일부러 섞어 둔 헷갈리는 정상 데이터를 하나도 걸지 않았습니다.

| 규모 (고객 계정) | 청구 내역 | 적재 | 검증 (규칙 7개) |
| --- | --- | --- | --- |
| 5개 | 1.1만 행 | 0.9초 | 0.21초 |
| 50개 | 10.9만 행 | 8.5초 | 2.9초 |
| 500개 | 107만 행 | 79초 | 50.7초 |

107만 행으로 키우다가 **적재 중 메모리 부족**(파일 전체를 메모리에 올리던 방식 → 5,000행씩 흘려보내도록 수정)과 **계정 ID가 13자리로 나오던 생성기 버그**(DB의 `CHAR(12)` 제약이 막아서 발견)를 찾아 고쳤습니다. 측정 환경은 MacBook(메모리 8GB)의 로컬 MySQL 8.4 기본 설정입니다. [측정 방법과 속도 개선 실험](docs/measurement.md), [이상 탐지 기준값을 정한 과정](docs/anomaly-tuning.md)

## 아키텍처

그림을 누르면 원본 크기로 볼 수 있습니다. 실선은 구현된 부분, 점선과 "예정"은 아직 하지 않은 부분입니다.

[![CloudBill Guard 아키텍처 구성도](docs/diagrams/architecture.svg)](docs/diagrams/architecture.svg)

가짜 데이터 생성기의 CSV는 CUR 2.0 형식에 맞춰 설계한 적재기를 통해 MySQL에 들어갑니다. 적재기는 결제 계정·청구 기간 단위로 데이터를 통째로 교체합니다. AWS는 월 마감 전까지 같은 달 파일을 여러 번 고쳐 보내기 때문입니다. 검증 규칙은 `src/main/resources/rules/` 안의 SQL 파일 하나씩이고, 정답지는 채점에만 쓰며 규칙은 읽지 않습니다. [기획](docs/plan.md), [가짜 데이터 설계](docs/fake-data-schema.md)

그림은 `python3 docs/diagrams/make_architecture.py`로 다시 만듭니다.

## 검증 규칙

| 코드 | 찾는 것 | 방법 | 금액 영향 |
| --- | --- | --- | --- |
| [R0](src/main/resources/rules/R0_invoice_reconciliation.sql) | 총액 대사 | 명세서 총액과 그 명세서에 속한 내역 합계 비교 (0.005달러 미만은 반올림으로 봄) | 차액 |
| [R1](src/main/resources/rules/R1_duplicate_charge.sql) | 중복 청구 | 계정·리소스·사용 유형·시각·사용량·금액이 모두 같은 내역 | 더 청구된 금액 |
| [R2](src/main/resources/rules/R2_missing_day.sql) | 누락 일자 | 리소스별 청구를 시각 순으로 늘어놓고 하루 이상 빈 곳 | 빠진 금액 (추정) |
| [R3](src/main/resources/rules/R3_rate_mismatch.sql) | 단가 불일치 | **그날 유효했던** 단가표 단가와 비교 | (청구 단가 - 단가표) × 사용량 |
| [R4](src/main/resources/rules/R4_untagged_cost.sql) | 태그 없는 비용 | 프로젝트 태그가 없는 리소스의 비용을 리소스 × 월로 합계 | 배분할 수 없는 금액 |
| [R5](src/main/resources/rules/R5_credit_mismatch.sql) | 크레딧·할인 반영 오류 | 계정·월·서비스별로 약정 할인율대로 계산한 크레딧과 실제 크레딧 비교 | 덜 들어간 할인액 |
| [A1](src/main/resources/rules/A1_daily_spike.sql) | 비용 급증 | 계정·서비스별 하루 비용이 직전 7일 평균의 3배 이상(+0.5달러) 또는 2배 이상(+20달러) | 평균보다 늘어난 금액 |

발견 사항은 `validation_finding`에 금액 영향과 함께 쌓이고, 실행마다 걸린 시간과 검사한 행 수가 `validation_run`에 남습니다.

## 월별 리포트

`report --month 2026-11` 명령이 그 달의 정산 리포트를 마크다운으로 만듭니다. 요약(사용 금액·크레딧·순 청구액·전월 대비), 고객 계정별 합계, 서비스별 사용 금액에 이어 발견 사항을 **성격별로 나눠** 금액 영향이 큰 순서로 보여 줍니다.

| 구역 | 규칙 | 금액의 뜻 |
| --- | --- | --- |
| 청구 오류 의심 | R0, R1, R2, R3, R5 | 고객에게 더(+) 또는 덜(-) 청구된 돈 |
| 비용 급증 | A1 | 평소보다 늘어난 돈. 원인 확인 필요 |
| 배분할 수 없는 비용 | R4 | 틀린 돈이 아니라 주인을 모르는 돈 |

R4 금액은 리소스 하나의 한 달 치라 다른 규칙보다 훨씬 커서, 한 표에 섞으면 진짜 청구 오류를 가립니다. [샘플 리포트](docs/sample-report-2026-11.md)

## AI 요약과 SQL 대조 검증

비용 급증(A1)은 기본적으로 Muse Glimmer 1.5 30B가 요약합니다. 연결 오류, 시간 초과, JSON 오류 또는 검증 실패 시 전체 목록을 Qwen3.6 35B-A3B로 다시 처리합니다. 두 모델이 모두 실패하면 SQL 조회 결과에서 비용과 날짜를 가져와 원인을 미확인으로 표시합니다. DB 조회나 파일 저장 오류는 호출자에게 전달합니다. 청구 오류 규칙(R0~R5)은 AI에 보내지 않습니다.

- 로컬 모델에는 고객 가명, 서비스, 날짜, 그날 비용과 직전 7일 평균을 보냅니다. `--dry-run`으로 입력을 확인할 수 있습니다.
- 아래 Claude 실험은 `--model claude-haiku-5-5`를 명시한 경우에 해당합니다. 외부 API 키와 비용이 필요합니다.

- **보내는 것**: 급증마다 그날 비용, 직전 7일 평균, 증가액, 리소스 수, 앞뒤 10일 일별 비용. 계정은 `고객-1` 같은 가명으로 바꾸고, 계정 번호가 들어 있는 리소스 ID는 보내지 않습니다 (`--dry-run`으로 보낼 내용을 그대로 확인할 수 있습니다)
- **응답 형식**: 구조화 출력(structured outputs)으로 JSON 모양을 강제합니다. 근거로 쓴 숫자는 받은 이름과 값 그대로 `evidence`에 적게 하고, 문장 안에는 숫자를 쓰지 않게 합니다. 그래야 AI가 말한 숫자를 빠짐없이 기계적으로 대조할 수 있습니다
- **검증**: 급증 번호·고객·서비스·날짜가 맞는지, 근거 숫자가 실제 값과 1센트 안에서 같은지, 받은 적 없는 숫자를 지어내지 않았는지, 문장에 숫자를 섞지 않았는지. 하나라도 틀린 항목은 요약에서 빼고 이유를 따로 적으며, 통과율을 기록합니다

**실제 호출 결과** (가짜 데이터, 11월 급증 3건, 2026-11-29):

| 호출 | 숫자·이름·날짜 대조 | 항목 통과 | 무슨 일이 있었나 |
| --- | --- | --- | --- |
| 1차 | 24/24 | **0/3** | AI가 숫자는 다 맞혔지만 지시를 어기고 문장에 날짜("11월 5일")를 썼다. 날짜까지 금지한 검증기가 맞는 답을 전부 버렸다 → 날짜는 금지 대신 **대조**하도록 검증기를 고침 |
| 2차 | 30/30 | 3/3 | 원본 응답 저장 기능의 버그로 본문을 잃음 → 고치고 "저장 후 다시 읽기" 테스트 추가 |
| 3차 | 28/28 | 3/3 | 원본을 저장해 두고 API 호출 없이 다시 검증해도 같은 결과 ([샘플](docs/sample-ai-summary-2026-11.md)) |

세 번 호출한 비용은 합계 약 0.003달러(약 4원)입니다. 검증기는 숫자·이름·날짜만 대조하고, "단가 요인일 수 있다" 같은 추론이 맞는지는 판단하지 못합니다. 자세한 내용은 [AI가 틀린 사례](docs/ai-failure-case.md)에 있습니다. 검증기 자체는 일부러 틀리게 꾸민 응답들로도 테스트했습니다 ([ClaimVerifierTest](src/test/java/com/cloudbillguard/ai/ClaimVerifierTest.java)).

## 기술 스택

| 분류 | 사용 기술 |
| --- | --- |
| App | Java 21, Spring Boot 4 (JdbcTemplate) |
| DB | MySQL 8.4 |
| 검증 규칙 | SQL (창 함수, CTE) |
| 테스트 | JUnit 5, 테스트 전용 DB |
| AI | Muse (llama.cpp), Qwen3.6 (Ollama), SQL, 선택형 Claude API 및 Qwen 2.5 |
| 서빙·배포 | K3s, KServe, Argo CD, Helm, Kustomize |
| 관측 | Prometheus, Grafana, Alertmanager, OpenTelemetry, Tempo |
| CI | GitHub Actions, Docker, gitleaks |
| AWS (배포 검증 후 삭제) | EC2, RDS, CloudWatch, SNS, Systems Manager, Terraform |
| 보류 | S3 (실제 CUR 파일 받기) |

## 진행 단계

- [x] 기획, AWS 계정·예산 체크리스트 ([기획](docs/plan.md), [작업 목록](docs/issues.md), [체크리스트](docs/week1-aws-checklist.md))
- [x] 가짜 CUR 데이터 생성기와 정답지 (시드가 같으면 결과도 같음)
- [x] CSV 적재기 (계정·청구 기간 단위 교체, 5,000행씩 스트리밍)
- [x] 검증 규칙 R0~R5, 이상 탐지 A1 (기준값은 시드 60개로 실험해 결정)
- [x] `score` 명령으로 탐지율·처리 시간 측정, 107만 행까지 규모 확장 측정
- [x] 검증 속도 개선 실험 (R2 17초 → 8초 채택, 인덱스는 측정 결과 손해라 미채택)
- [x] 월별 리포트 (계정·서비스별 합계, 전월 대비 증감률, 발견 사항을 성격별로) ([샘플](docs/sample-report-2026-11.md))
- [x] AI 요약과 검증 (입력 가명 처리, 근거 숫자·날짜 대조, 원본 저장 후 재검증), 실제 호출 3회와 AI가 틀린 사례 기록 ([사례](docs/ai-failure-case.md))
- [x] SNS 알림: 일부러 실패를 내서 CloudWatch 경보와 메일 수신 확인 ([기록](docs/aws-validation-20261227.md))
- [x] 로컬 LLM을 KServe·Argo CD로 서빙, 지표·경보·분산 추적, 요청 병렬화, 모델 크기 비교 ([기록](docs/local-llm.md))
- [x] GitHub Actions CI: 푸시마다 Java 테스트 54개(탐지율 회귀 검사 포함)와 KServe 모델 테스트 5개, 자동 복구·알림 테스트 12개, 비밀값 검사(gitleaks), Docker 이미지 빌드
- [x] EC2·RDS 배포, 배포 자동화, CloudWatch (12/27 생성, 12/28 삭제) ([기록](docs/aws-validation-20261227.md))
- [ ] 서버 자동 복구: Docker 중지와 디스크 부족. 코드와 로컬 테스트만 완료, AWS 실험 전 ([설계](docs/recovery/README.md))

실제 AWS CUR 파일의 적재와 형식 대조는 보류했습니다. 일정과 진행 기록은 [일정표](docs/timeline.md)에 있습니다.

## 로컬 실행

필요한 것: Java 21, MySQL 8

```bash
./scripts/setup-local-db.sh        # DB, 앱 전용 사용자, .env 생성 (root 비밀번호를 한 번 물어봄)
set -a; source .env; set +a

./gradlew bootRun                                          # DB 연결 확인, 테이블 자동 생성
./gradlew fakeData                                         # data/에 가짜 CSV 5개 생성 (시드 42, DB 필요 없음)
./gradlew bootRun --args="load-fake --seed 42"             # 가짜 데이터 적재
./gradlew bootRun --args="load-cur 경로/CUR.csv.gz"         # 실제 CUR 파일 적재
./gradlew bootRun --args="validate"                        # 검증 규칙 7개 실행
./gradlew bootRun --args="report --month 2026-11"          # 월별 리포트 (data/reports/)
./gradlew bootRun --args="ai-summary --month 2026-11 --dry-run"  # AI에 보낼 내용 확인 (호출 안 함)
./gradlew bootRun --args="ai-summary --month 2026-11"      # 기본 자동 전환 경로, 외부 API 호출 없음
./gradlew bootRun --args="ai-summary --month 2026-11 --from data/reports/ai-raw-2026-11.json"  # 저장한 응답 다시 검증 (호출 없음)
./gradlew bootRun --args="score --seeds 41-60"             # 탐지율·처리 시간 측정
./gradlew bootRun --args="score --seeds 42-44 --accounts 50"  # 규모를 바꿔 측정
./gradlew test                                             # 테스트 54개 (테스트 전용 DB cloudbill_test 사용, 탐지율 회귀 검사 포함)
```

## 폴더 구조

```
src/main/java/.../fakedata/    # 가짜 CUR 데이터와 정답지 생성기
src/main/java/.../ingest/      # CSV 적재기
src/main/java/.../validation/  # 규칙 실행기(Validator), 채점기(Scorer)
src/main/java/.../report/      # 월별 리포트
src/main/java/.../ai/          # AI 입력(가명 처리), 모델 전환, 응답 검증기
src/main/resources/rules/      # 검증 규칙 SQL 7개
src/main/resources/schema.sql  # 테이블 정의 (앱 시작 시 생성)
scripts/                       # 로컬 DB 준비 스크립트
docs/                          # 기획, 결정 기록, 측정, 그림
```

## 비용

12/27 시드니 EC2와 RDS에서 가상 데이터 11,143행을 6.181초에 적재하고 1.161초에 검증했습니다. 12/28 같은 시드에서 CSV 적재는 3.030초, SQL 검증은 0.508초였습니다. 두 번 모두 정답 60개를 탐지했고 오탐은 없었습니다. [실측 결과와 비용 반영 범위](docs/aws-validation-20261227.md) · [시연 영상 2분 30초](docs/demo/CloudBill-Guard.mp4) · [11월 가상 정산서](docs/demo/report-2026-11.md)

Claude API는 최소 금액 5달러를 충전했고, 실제로 쓴 것은 3회 호출에 약 0.003달러입니다. 12/27~28에 EC2(`t4g.small`)와 RDS(`db.t4g.micro`)를 약 23시간 켠 사용료는 **약 0.81달러**(12/30 조회)이고 전액 크레딧으로 처리됐습니다. 삭제를 잊고 한 달 켜 두면 약 41달러로 추산합니다. NAT Gateway는 쓰지 않습니다. Claude 요약은 가장 싼 모델(Haiku 5.5)로 1회 약 0.001달러(실측)입니다. [항목별 비용과 계산](docs/cost.md)

## 설계에서 내린 결정

모든 결정과 버린 대안, 그 이유는 [결정 기록](docs/decisions.md)에 있습니다. 그중 몇 가지입니다.

- **데이터는 Cost Explorer API가 아니라 CUR 2.0 파일로**: API는 요청마다 요금이 들고, CUR가 실제 정산 데이터에 더 가깝습니다
- **탐지율과 함께 오탐 수를 반드시 기록**: 의심스러운 것을 전부 걸면 탐지율은 100%가 됩니다
- **이상 탐지 기준값은 고르는 데이터와 확인하는 데이터를 나눠서 실험**: 같은 데이터로 고르고 채점했을 때 97%였던 탐지율이 처음 보는 데이터에서는 92%로 떨어지는 것을 확인했습니다
- **인덱스는 측정해 보고 넣지 않음**: 적재 직후 검증하는 실제 흐름에서는 빨라지지 않고 적재만 79초 → 121초로 느려졌고, 다른 규칙까지 느려지는 부작용이 있었습니다
- **테스트는 전용 DB 사용**: 테스트가 개발용 데이터를 덮어써서 검증 결과가 정답지와 안 맞아 보이는 문제를 겪고 분리했습니다

**이 저장소의 청구 데이터는 모두 가짜입니다.** 실제 AWS CUR 2.0과 같은 열 이름을 쓰지만 계정, 리소스, 단가는 지어낸 값입니다.

## Muse Glimmer 1.5 30B 로컬 요약

Java 21과 llama-server가 필요합니다. 기본 모델 파일은
`~/Models/muse-bench/Muse-Glimmer-1.5-30B-INT4-Q4_K.gguf`입니다.
다른 위치에 설치했다면 환경변수 `MUSE_GGUF`에 절대 경로를 지정하세요.

```bash
./scripts/muse-demo.sh sample       # DB 없이 한 건 검증
./scripts/muse-demo.sh              # 로컬 MySQL의 2026-11 샘플 요약과 대조
./scripts/local-sql-demo.sh muse-replay  # 저장된 JSON을 DB와 다시 대조
```

기본 실행은 `./scripts/muse-demo.sh` 또는 `./scripts/local-sql-demo.sh auto`입니다.
`ai-summary`도 모델 옵션이 없으면 같은 순서로 전환합니다.
127.0.0.1:18085에 기존 Muse 서버가 있으면 재사용합니다. 없으면 llama-server를 시작하고 완료 또는 전환 시 직접 시작한 프로세스만 종료합니다.
Qwen3.6은 로컬 Ollama에 `qwen3.6:35b-a3b`가 설치돼 있어야 합니다. 기본 포트는 11434이며 `CLOUDBILL_OLLAMA_PORT`로 변경합니다.
Muse 준비 대기는 최대 약 90초이며 HTTP 요청별 제한은 Muse 60초, Ollama 90초입니다. 여러 건이면 총 시간은 더 길어질 수 있습니다.
자동 실행 결과는 `data/reports/ai-raw-YYYY-MM-auto.json` 및 `ai-summary-YYYY-MM-auto.md`입니다. 실제 사용 경로는 콘솔과 Markdown에 표시됩니다.
`--from`은 재추론 없이 저장본을 검증합니다. `./scripts/muse-demo.sh sql`은 Muse 단독 테스트입니다.
SQL 실행은 기존 local-sql-demo.sh와 같은 DB 설정이 필요합니다.
서버가 이미 실행 중이면 `./scripts/local-sql-demo.sh muse`를 사용하세요.
다른 달은 서버 실행 중에 DB 설정 후 `./gradlew bootRun --args="ai-summary --month 2026-11 --model muse"`에서 월을 바꿉니다.
`--model muse`는 외부 API를 호출하지 않으며 검증한 결과를
`data/reports/ai-raw-YYYY-MM-muse.json`과 `ai-summary-YYYY-MM-muse.md`로 저장합니다.
기존 로컬 모델은 `--model local`로 선택합니다. 명시적인 `--model muse`와 `--model local`은 단일 모델 검증을 위해 자동 전환하지 않습니다.

### Prometheus와 Grafana에서 자동 전환 확인

Colima cloudbill 프로필의 기존 모니터링 스택을 사용한다. 프로젝트 경로를 호스트와 VM에서 공유해야 한다. 호스트별 경로 때문에 기존 Argo CD 리소스와 분리해 설치한다.

```bash
./scripts/fallback-monitor.sh
kubectl --context colima-cloudbill -n monitoring port-forward svc/lab-grafana 13031:80
```

[CloudBill Guard · Fallback](http://127.0.0.1:13031/d/cloudbill-fallback/cloudbill-guard-c2b7-fallback)에서 live는 일반 실행, drill은 CLOUDBILL_DRILL=1로 구분한 실험이다. 이 변수는 지표만 분리하며 장애를 만들지는 않는다. 첫 실행 전에는 해당 모드에 데이터가 없다.

- 자동 경로에서 보고서 한 묶음을 모델별 한 번의 시도로 센다. Muse에서 SQL까지 내려가면 전환 두 번이다. 평균 시간은 서버 준비와 실패를 포함한 시도별 누적 평균이다.
- 검증 실패율은 JSON 형식 또는 내용 대조 실패 횟수를 전체 시도 횟수로 나눈 값이다. 연결과 시간 초과는 error, 검증 실패는 invalid로 구분한다. 환각률을 뜻하지 않는다.
- 마지막 선택과 누적값은 경로 결정 시 data/fallback-metrics 아래에 저장한다. 고객, 금액, 오류 본문은 기록하지 않는다. 파일을 지우면 누적값이 초기화된다. 보고서 파일 저장 성공 여부는 별도로 확인한다.
- 수집 상태는 5초 주기의 exporter 연결 상태이다. 작업 자체가 최근 실행됐는지는 마지막 실행 이후 패널에서 확인한다.

### Alertmanager와 Mac 알림 센터

`./scripts/fallback-monitor.sh` 실행 후 Mac에서 `python3 scripts/fallback-notify.py install`로 로그인 사용자용 LaunchAgent를 설치한다. 기존 Alertmanager의 cloudbill-notify 수신 로그를 15초 간격으로 확인하고 발생과 해제를 알린다. 알림 허용과 집중 모드 설정에 따라 배너가 표시되지 않을 수 있다.

- 일반 실행의 마지막 선택이 Qwen3.6이면 경고, SQL이면 심각 경보다. 다음 실행에서 경로가 바뀌면 이전 경보가 해제된다. 경보 해제가 반드시 Muse 복구를 의미하지는 않는다.
- 최근 15분간 수집한 전체 시도 증가분 중 검증 실패가 20% 이상이면 경고한다. 최초 수집 이전의 실패는 증가분에 포함되지 않는다.
- 수집기 연결이 1분간 없으면 심각 경보다. drill 지표는 모델 경보에서 제외한다.
- `./scripts/llm-alert.sh fallback`은 전용 테스트 경보를 발생시키고 해제한다. `./scripts/llm-alert.sh status`로 수신 로그를 확인한다.
- Mac 전달 기록은 `~/Library/Application Support/local.cloudbill.fallback-notify/events.log`에 남는다. `python3 scripts/fallback-notify.py remove`로 자동 알림을 중지하고 로그인 등록을 해제한다.

Mac 로그인과 Colima 모니터링 스택이 필요하다. 최근 1시간 이내 수신 로그 최대 500줄을 조회하므로 클러스터 전체 장애나 장시간 오프라인 상태에서는 알림이 누락될 수 있다.

### Slack 알림 추가

Mac의 기존 Fallback 알림 에이전트가 같은 Alertmanager 수신 기록을 Slack에도 전달한다. 전송 대상은 Incoming Webhook을 발급할 때 선택한 채널이다.

1. 프로젝트 루트에서 `python3 scripts/fallback-notify.py slack`을 실행하고 숨김 입력란에 웹훅 주소를 붙여 넣는다. Slack이 연결 테스트 메시지를 수락하면 로그인 에이전트를 등록한다.
2. `./scripts/llm-alert.sh fallback`으로 발생과 해제 두 메시지를 확인한다.
3. Slack만 해제하려면 `python3 scripts/fallback-notify.py slack-remove`를 실행한다.

웹훅은 Mac의 `~/Library/Application Support/local.cloudbill.fallback-notify/slack.json`에 소유자 전용 권한으로 저장한다. 파일 내용은 암호화되지 않는다. Git과 채팅에 공유하지 않는다. 개별 전송 성공 시에만 Slack 처리 위치를 갱신한다. 수신기 로그 보존과 Mac 로그인 조건은 위와 같다.

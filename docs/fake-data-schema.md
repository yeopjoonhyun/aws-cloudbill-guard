# 가짜 데이터 생성기와 MySQL 스키마 설계

## 1. 설계 원칙
1. **실제 CUR 2.0과 같은 모양의 CSV를 만든다.** 그래야 적재기가 하나로 끝나고, 실제 데이터와 가짜 데이터가 같은 길로 들어온다.
2. **오류를 심을 때 정답지(`planted_error`)를 함께 남긴다.** "심어 둔 오류 중 몇 %를 찾았나"를 숫자로 잴 수 있는 유일한 방법이다.
3. **검증 규칙은 정답지를 절대 읽지 않는다.** 정답지는 채점할 때만 쓴다. (규칙이 정답지를 보면 탐지율 100%가 거짓으로 나온다)
4. **시드값 하나로 결과가 똑같이 재현된다.** README 수치를 누가 다시 돌려도 같은 값이 나와야 한다.
5. 가짜 데이터임을 README와 CSV 파일명(`fake_`로 시작)에 표시한다.

## 2. 생성할 시나리오
MSP(클라우드 재판매 회사)가 고객사 여러 곳의 AWS 요금을 한 결제 계정으로 받아 고객별로 나눠 청구하는 상황을 흉내 낸다.

| 항목 | 기본값 |
|---|---|
| 결제(payer) 계정 | 1개 |
| 고객(linked) 계정 | 5개 |
| 기간 | 3개월, 일 단위 |
| 서비스 | EC2, RDS, S3, Lambda, CloudFront, DataTransfer |
| 계정당 리소스 | 10~30개 |
| 통화 | USD |

### 심을 오류와 이상 (정답지에 기록되는 종류)
| 코드 | 무엇 | 심는 방법 | 잡는 규칙 |
|---|---|---|---|
| `DUPLICATE` | 중복 청구 | 같은 행을 새 `line_item_id`로 한 번 더 넣음 | R1 |
| `MISSING_DAY` | 누락 일자 | 매일 돌던 리소스의 하루치 행을 뺌 | R2 |
| `RATE_MISMATCH` | 단가 불일치 | `unblended_rate`를 단가표와 다르게, 비용도 그 단가로 계산 | R3 |
| `UNTAGGED` | 태그 없는 리소스 | 리소스 하나의 모든 행에서 `resource_tags`를 비움 (리소스 단위로 채점) | R4 |
| `CREDIT_ERROR` | 크레딧·할인 누락/과소 | 계정·월·서비스별 크레딧 행을 빼거나 금액을 절반으로 | R5 |
| `SPIKE` | 비용 급증 | 특정 계정·서비스의 며칠치 사용량을 3~10배로 | 이상 탐지 |
| `INVOICE_MISMATCH` | 청구서 총액 ≠ 내역 합계 | 명세서 총액을 내역 합계와 0.01~50달러 다르게 기록 | R0 |

정상 데이터에도 헷갈리기 쉬운 경우를 일부러 섞는다. 규칙이 오탐을 내는지 시험하기 위해서다.
- 같은 날 같은 리소스에 사용 유형이 다른 행 2개 (중복이 아님)
- 월중에 새로 생긴 리소스, 월중에 삭제된 리소스 (누락 일자가 아님)
- 원래 사용량이 들쭉날쭉한 서비스 (급증이 아님)
- 단가표의 단가가 월중에 바뀌는 경우 (`effective_from` 기준이면 정상)

## 3. MySQL 스키마 (1주차에 만들 것만)

실제 SQL은 [`src/main/resources/schema.sql`](../src/main/resources/schema.sql) 한 곳에만 둔다. 앱이 켜질 때 자동으로 실행된다.

| 테이블 | 역할 |
|---|---|
| `billing_line_item` | 청구 내역. CUR 2.0 열 이름 그대로 |
| `price_catalog` | 단가표. 기간별 단가 (R3 기준) |
| `credit_agreement` | 고객별 할인율 (R5 기준) |
| `invoice` | 고객 계정별 월 명세서 총액 (R0 기준). 실제 AWS 청구서는 결제 계정 단위지만, 대사할 표본을 늘리려고 고객별로 나눴다 |
| `planted_error` | 정답지 (채점 전용) |

적재 방식: 한 청구 기간의 행을 트랜잭션 안에서 DELETE 후 INSERT. AWS는 월 마감 전까지 같은 달 파일을 여러 번 고쳐 보내므로, 행을 추가만 하면 중복이 생긴다.

`validation_run`, `validation_finding`은 2주차(2-1), AI 관련 테이블은 3주차에 실제로 필요한 모양을 보고 만든다.

## 4. 생성기 입력과 출력
- 입력: `--seed 42 --accounts 5 --months 3 --start 2026-09 --errors DUPLICATE=20,MISSING_DAY=10,RATE_MISMATCH=15,UNTAGGED=5,CREDIT_ERROR=4,SPIKE=3,INVOICE_MISMATCH=3 --out data` (모두 생략 가능, 위 값이 기본값)
- 실행: `./gradlew fakeData` 또는 `./gradlew fakeData --args="--seed 7"`
- 출력:
  - `data/fake_cur_seed42.csv` — CUR 2.0 열 이름을 쓴 청구 데이터
  - `data/fake_answer_key_seed42.csv` — `planted_error` 테이블에 넣을 정답지
  - `data/fake_price_catalog.csv`, `data/fake_credit_agreement.csv`, `data/fake_invoice.csv` — 기준표

## 5. 아직 확인할 것
- 실제 CUR 2.0 파일의 열 이름·형식 (체크리스트 C의 마지막 항목). 위 열 이름은 문서 기준이므로 실제 파일과 다르면 실제를 따른다.
- `line_item_line_item_type`에 실제로 어떤 값들이 나오는지 (크레딧·할인 규칙이 여기에 기댄다)

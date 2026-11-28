# CloudBill Guard

AWS 청구 데이터를 검증해 정산 오류와 이상 비용을 찾는 도구. (작성 중)
기획은 [docs/plan.md](docs/plan.md), 작업 목록은 [docs/issues.md](docs/issues.md) 참고.

## 로컬 실행

필요한 것: Java 21, MySQL 8

1. DB와 전용 사용자 만들기 (한 번만). root 비밀번호를 물어보고, 앱 비밀번호는 무작위로 만들어 `.env`에 쓴다 (깃에 안 올라감)
   ```bash
   ./scripts/setup-local-db.sh
   ```
2. 환경변수를 불러와서 실행
   ```bash
   set -a; source .env; set +a
   ./gradlew bootRun
   ```
   `DB 연결 OK: MySQL 8.x` 가 보이면 성공. 이때 테이블도 자동으로 만들어진다.
3. 가짜 데이터 적재 (아래 "가짜 데이터 만들기"를 먼저)
   ```bash
   ./gradlew bootRun --args="load-fake --seed 42"
   ./gradlew bootRun --args="load-cur 경로/실제CUR.csv.gz"   # 실제 CUR 파일
   ./gradlew bootRun --args="validate"                       # 검증 규칙 실행 (규칙 = src/main/resources/rules/*.sql)
   ./gradlew bootRun --args="score --seeds 41-60"            # 탐지율·처리 시간 측정 (docs/measurement.md)
   ./gradlew test                                            # 전체 테스트 (테스트 전용 DB cloudbill_test 사용)
   ```

## 가짜 데이터 만들기 (DB 필요 없음)

```bash
./gradlew fakeData                      # data/ 폴더에 CSV 5개 생성 (시드 42)
./gradlew fakeData --args="--seed 7"    # 다른 시드
./gradlew test --tests 'com.cloudbillguard.fakedata.*'   # 생성기 테스트
```

**이 데이터는 가짜다.** 실제 AWS CUR 2.0과 같은 열 이름을 쓰지만 계정, 리소스, 단가는 모두 지어낸 값이다. 설계는 [docs/fake-data-schema.md](docs/fake-data-schema.md).

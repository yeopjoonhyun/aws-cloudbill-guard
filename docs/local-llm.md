# Phase 1 · 가상 청구 한 건 대조하기

기준 커밋 1fb87d1. AI가 환경 점검, 코드 작성과 실행을 수행했다. 사용자 직접 실습은 아래 결과와 비교해 기록한다.

## 첫 실행

저장소 루트에서 Java 21로 실행한다. 모델은 Git 밖에 보관한다. 이미 서버가 실행 중이면 두 번째 터미널부터 시작한다.

```sh
# 최초 설치가 필요한 경우
brew install llama.cpp
mkdir -p ../work/local
curl -fL https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/9217f5db79a29953eb74d5343926648285ec7e67/qwen2.5-0.5b-instruct-q4_k_m.gguf -o ../work/local/model.gguf
shasum -a 256 ../work/local/model.gguf
```

Qwen2.5 0.5B Instruct, Apache-2.0, Q4_K_M. 내려받는 중 실행하면 모델 로딩이 실패했다. 완료 후 SHA-256이 아래와 같은지 확인한다.

```text
74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db
```

첫 터미널에서 서버를 시작한다. 실측 버전은 llama.cpp 1.2.0 build 13368 (7b923e60a)이다. 종료는 Ctrl+C.

```sh
llama-server -m ../work/local/model.gguf --host 127.0.0.1 --port 18080 -c 2048
```

Docker로 서버를 대신 실행할 때는 아래 명령을 쓴다. 이 경로는 미검증이며 server 태그는 변경될 수 있다.

```sh
docker run --rm -p 127.0.0.1:18080:8080 -v "$(cd ../work/local && pwd)/model.gguf:/model.gguf:ro" ghcr.io/ggml-org/llama.cpp:server -m /model.gguf --host 0.0.0.0 --port 8080 -c 2048
```

두 번째 터미널에서 같은 저장소로 이동한다.

```sh
curl -fsS http://127.0.0.1:18080/health
./gradlew -q localDemo
./gradlew test --tests 'com.cloudbillguard.ai.*'
```

기대값과 실측 모두 고객-1, 2026-11-15, 42.50 USD, 검증 통과 1/1이다. 직전 평균은 10 USD다. 42.5와 42.50은 같은 금액이다. 모델은 사용량 증가 가능성과 사용량 확인을 골랐다. 실제 원인을 알려면 사용량 자료가 더 필요하다.

## 앱 연동과 면접 포인트

가상 데이터가 적재된 MySQL과 DB 환경변수가 준비된 경우에만 실행한다.

```sh
./gradlew bootRun --args='ai-summary --month 2026-11 --model local'
```

--model local을 생략하면 기존 Claude 경로이므로 주의한다. AnomalyContext가 만든 가명과 서비스, 날짜, 당일 비용, 직전 평균만 건별로 전송한다. 번호와 서비스는 Java에서 붙인다. 성공 시 data/reports 아래 -local 파일을 만든다. 로컬 재검증은 --model local --from data/reports/ai-raw-2026-11-local.json을 함께 쓴다.

왜 JSON 형식을 제한해도 검증이 필요할까? 형식이 맞아도 날짜와 금액이 틀릴 수 있다. ClaimVerifier가 원자료를 대조하고 LocalSummary가 금액 일치와 문구 목록을 추가 검사한다. 가설의 사실 여부는 판정하지 않는다. 테스트에서 금액, 날짜, 미등록 고객, 원인 단정을 각각 거부했다. HTTP 실패, 60초 요청 제한 초과, JSON 파싱 오류 시 예외로 중단하며 유료 호출로 전환하지 않는다.

다음 실습은 같은 입력으로 1.5B와 비교하고 SQL 연동을 확인하는 것이다. 직접 실행한 날짜, 출력, 예상과 달랐던 점을 기록한다.

전체 테스트는 기존 MySQL 인증 실패 후 별도 임시 MySQL에서 35건 통과했다. KServe 두 서비스는 Ready였고 Argo CD는 Healthy / OutOfSync 상태로 유지했다.

## 직접 실습 중 발견한 가명 불일치

사용자 실행에서 검증 실패가 발생했다. 당시 화면에는 세부 항목이 없었다. AI가 재현한 6회 중 4회에서 모델이 고객-1을 고객-2로 바꿨다. JVM마다 Map.of의 키 출력 순서가 달랐으며 순서에 따라 결과도 달라졌다.

입력 순서를 고정하고 JSON 스키마에서 해당 건의 가명만 허용했다. 검증 실패 시 항목별 이유를 표시한다. 수정 후 AI가 같은 가상 사례로 10회 연속 통과를 확인했다. 가명은 생성 단계에서 제한되므로 이 결과로 모델의 가명 복사 정확도를 평가할 수 없다.

## 2차 실습 · 모델 크기와 응답 시간 비교

사용자가 수정 후 직접 localDemo를 실행해 검증 통과 1/1을 확인했다. 다음 비교 실험은 AI가 준비했다.

두 모델 모두 Q4_K_M으로 양자화해 모델 크기에 따른 차이를 관찰한다. 1.5B의 모델 파일은 1,117,320,736바이트다. Qwen2.5-1.5B-Instruct-GGUF의 라이선스는 Apache-2.0이다. 아래 주소에서 리비전을 고정했다.

처음 설치할 때만 저장소 루트에서 실행한다.

```sh
curl -fL https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/91cad51170dc346986eccefdc2dd33a9da36ead9/qwen2.5-1.5b-instruct-q4_k_m.gguf -o ../work/local/model15.gguf
echo '6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e  ../work/local/model15.gguf' | shasum -a 256 -c -
```

0.5B 서버는 18080에 그대로 둔다. 해시 검사에서 OK가 나오면 별도 터미널에서 1.5B를 시작한다. 이미 서버가 켜져 있으면 이 단계는 건너뛴다.

```sh
llama-server -m ../work/local/model15.gguf --host 127.0.0.1 --port 18081 -c 2048
```

실습용 터미널에서 두 서버가 모두 ok인지 확인한 뒤 비교한다.

```sh
curl -fsS http://127.0.0.1:18080/health
curl -fsS http://127.0.0.1:18081/health
./gradlew -q compareLocal
```

각 서버에 한 번씩 준비 요청을 보낸 뒤, 기존 사례와 날짜·금액을 변경한 네 사례를 순서대로 보낸다. 각 사례에서 먼저 호출하는 모델을 번갈아 바꾼다. 시간은 Java에서 HTTP 클라이언트를 만들기 직전부터 응답을 파싱하고 검증할 때까지 측정한다. 서버 시작과 Gradle 빌드는 제외한다. 검증 실패가 있으면 결과를 출력한 후 작업이 실패한다.

두 모델 모두 고객 가명과 한국어 문구 선택지가 제한된다. 가설이 타당한지 판단하려면 별도의 사용량과 요금 변경 이력이 필요하다. 같은 사례가 캐시에 남을 수 있으므로 한 번의 비교로 일반적인 성능을 판단할 수 없다.

### AI 측정 결과 · 2026-12-21

~~~text
0.5B 2026-11-15 42.5 USD 통과 690 ms · 사용량 증가 가능성 · 서비스 사용량을 확인하세요.
1.5B 2026-11-15 42.5 USD 통과 1148 ms · 사용량 증가 가능성 · 서비스 사용량을 확인하세요.
1.5B 2026-11-16 79.23 USD 통과 1304 ms · 사용량 증가 가능성 · 서비스 사용량을 확인하세요.
0.5B 2026-11-16 79.23 USD 통과 701 ms · 사용량 증가 가능성 · 서비스 사용량을 확인하세요.
0.5B 2026-12-01 123.45 USD 통과 700 ms · 사용량 증가 가능성 · 서비스 사용량을 확인하세요.
1.5B 2026-12-01 123.45 USD 통과 1177 ms · 사용량 증가 가능성 · 서비스 사용량을 확인하세요.
1.5B 2026-12-09 51.07 USD 통과 1169 ms · 사용량 증가 가능성 · 서비스 사용량을 확인하세요.
0.5B 2026-12-09 51.07 USD 통과 700 ms · 사용량 증가 가능성 · 서비스 사용량을 확인하세요.
0.5B 2026-12-18 300.0 USD 통과 709 ms · 사용량 증가 가능성 · 서비스 사용량을 확인하세요.
1.5B 2026-12-18 300.0 USD 통과 1194 ms · 사용량 증가 가능성 · 서비스 사용량을 확인하세요.
0.5B 검증 통과 5/5 · 성공 평균 700 ms
1.5B 검증 통과 5/5 · 성공 평균 1198 ms
~~~

이 다섯 건에서는 두 모델의 검증 결과가 같고 0.5B의 평균 시간이 약 42% 짧았다. 두 모델이 매번 같은 가설을 선택했으므로 원인 구분 능력은 확인하지 못했다. 기존 기본 모델을 유지한다.

사용자가 compareLocal을 직접 실행해 두 모델 모두 5/5 통과를 확인했다. 위 시간은 AI 측정치다.

## 3차 실습 · 기존 MySQL에서 11월 급증 요약하기

AI가 MySQL 8.4.11의 cloudbill에서 확인한 데이터는 fake_cur_seed42.csv 11,143행이다. 이전 107만 행 실험과 구분한다. 기존 validation_run 1번의 A1 결과를 읽고 원본 Usage 비용을 계정·서비스·날짜별로 합산했다. 탐지 규칙은 재실행하지 않았다.

저장소 루트에서 실행한다. 로컬 18080의 0.5B를 사용한다. DB_PASSWORD 또는 .env의 DB_PASSWORD가 필요하다. 이 컴퓨터에서는 Git에서 제외한 data/local-db-path에 기존 프로젝트 .env 경로만 기록했다. DB 초기화는 비활성화했다.

```sh
./scripts/local-sql-demo.sh
./scripts/local-sql-demo.sh replay
```

첫 명령은 data/reports 아래 해당 월의 local JSON과 Markdown을 갱신한다. 두 번째는 저장한 JSON을 현재 DB와 대조해 reverified Markdown을 갱신한다. AI 실행 결과는 둘 다 3/3, 12/12였고 두 Markdown이 동일했다. 11월 5일 CloudFront 94.75 USD, 6일 S3 5.82 USD, 23일 S3 8.89 USD였다. 항목마다 가명, 서비스, 날짜, 당일 비용을 대조한다. 서비스는 Java가 붙이고 가명은 출력이 제한된다. 원인 가설은 검증 수치에 포함되지 않는다. 보고서에 가상 계정 번호가 있어 Git에는 올리지 않는다.

사용자가 MySQL 연동 실습에서 3/3과 12/12 통과를 직접 확인했다.

## 4차 실습 · 장애를 구분하고 잘못된 요약 차단하기

저장소 루트에서 실행한다. 첫 명령은 임시 HTTP 서버만 사용하며 MySQL과 기존 보고서를 건드리지 않는다. 두 번째 명령은 18080의 실제 모델을 사용한다.

```sh
./gradlew failureDemo --console=plain
./gradlew -q localDemo
```

AI 실행 결과는 모의 실험 6/6, 실제 모델 1/1이었다. AI 패키지 테스트 19개와 bootJar도 통과했다. 첫 명령에서 장애 항목의 PASSED는 Java가 예상한 이유로 응답을 거부했다는 뜻이다.

| 주입한 상황 | 기대 동작 | 운영자가 먼저 확인할 것 |
|---|---|---|
| 임시 서버 종료 | 연결 실패 | 서버 프로세스와 포트 |
| 요청 수신 후 응답 지연 | 시간 초과 | 요청 대기량과 추론 시간 |
| HTTP 503 | 서비스 오류 | 서버 준비 상태와 로그 |
| HTTP 200, 본문 안의 모델 JSON 손상 | JSON 형식 오류 | 출력 형식과 응답 잘림 |
| HTTP 200, 42.50 USD를 420.50으로 변경 | 금액 대조 실패 | 원자료와 생성 금액 |
| 정상 42.50 USD | 검증 통과 | 정상 기준 확인 |

실습에서만 지연 제한을 500ms로 단축했다. 일반 요청은 60초다. 실패하면 해당 요약 요청이 중단되며 유료 API를 호출하지 않는다. 실제 서버를 중단하거나 자동 복구를 검증한 실험은 아니다.

면접 연습 질문 — HTTP 200인데도 청구 보고서를 발행하면 안 되는 경우는 언제일까? JSON을 읽을 수 있는지, 읽은 값이 원자료와 일치하는지를 각각 설명해 본다.

사용자 화면에서 실제 localDemo 1/1을 확인했다. 장애 모의 실험 6/6은 AI 실행 기록이다.

## 5차 실습 · containerd에서 Qwen 0.5B 실행

Colima cloudbill 프로필의 containerd와 nerdctl을 사용한다. Java는 Mac에서 실행하고 llama.cpp만 컨테이너에 배치한다. 호스트 127.0.0.1:18082를 컨테이너의 8080으로 전달한다. 기존 18080과 18081은 유지한다. KServe 배포는 다음 단계다.

저장소 루트에서 실행한다. 최초 생성 시 1차 실습의 모델 파일과 Colima에 공유된 저장소 경로가 필요하다. 이 Mac에서는 저장소만 공유되어 data/models/qwen05.gguf에 기존 모델의 하드 링크를 만들었다. Git에서 제외하고 컨테이너에는 읽기 전용으로 연결했다. 이미지 식별자는 scripts/container-demo.sh에 고정했다.

```sh
./scripts/container-demo.sh start
colima nerdctl -p cloudbill -- ps
./scripts/container-demo.sh check
```

AI가 18082에서 검증 통과 1/1과 컨테이너 요청 로그를 확인했다. 선택 실습은 아래 명령을 한 줄씩 실행한다. 두 번째 명령에서 연결 실패가 예상된다. 마지막 명령으로 직접 복구한다.

```sh
./scripts/container-demo.sh stop
./gradlew -q localDemo --args=--container
curl -fsS http://127.0.0.1:18080/health
./scripts/container-demo.sh start
```

AI 실측에서 중지 시 nerdctl 정리 지연과 재시작 전 네트워크 네임스페이스 경고가 발생했다. 18082 연결 실패, 18080 정상, 재시작 후 18082 검증 통과 1/1을 확인했다. 자동 복구는 시험하지 않았다.

사용자가 컨테이너 Up, 18082의 health 정상, 검증 1/1을 직접 확인했다.

## Phase 2-1 · KServe에 별도 LLM 배포

AI가 colima-cloudbill의 cloudbill-lab에 cloudbill-llm을 직접 배포했다. 기존 cloudbill과 cloudbill-v3-eval도 Ready=True였다. Argo CD 동기화는 수행하지 않았다.

단일 노드 실습 전용이다. 저장소의 data/models/qwen05.gguf를 Colima가 같은 경로로 공유해야 한다. scripts/kserve-llm.sh deploy는 해시를 확인한 뒤 llmops/qwen.yaml.in에 경로를 넣어 적용한다. 모델 파일은 hostPath로 읽기 전용 연결한다. 여러 노드로 확장하려면 모델 저장 방식을 바꿔야 한다.

```sh
kubectl --context colima-cloudbill -n cloudbill-lab get isvc
kubectl --context colima-cloudbill -n cloudbill-lab get pods -l serving.kserve.io/inferenceservice=cloudbill-llm
./scripts/kserve-llm.sh check
```

현재 배포는 실행 중이다. 재생성이 필요할 때만 ./scripts/kserve-llm.sh deploy를 사용한다. check는 Service를 통해 대상 Pod를 찾아 127.0.0.1:18083에서 포트 포워딩하고 종료 시 연결만 닫는다. 외부 Ingress나 클러스터 내부 부하 분산은 시험하지 않았다.

Pod 한 개, CPU 요청 1코어와 상한 2코어, 메모리 요청 1Gi와 상한 2Gi로 시작했다. GPU 오프로딩은 껐다. startupProbe는 기동, readinessProbe는 요청 수신 준비, livenessProbe는 실행 중 응답 여부를 /health로 점검한다. 최초 이미지 다운로드 25.064초, 서버 로그에서 모델 로드 완료 시점 약 0.47초, Java 검증 1/1을 확인했다. Pod 재생성과 버전 복구는 후속 실습이다.

사용자 화면에서 세 서비스 Ready=True, LLM Pod 1/1 Running, CPU 1m 및 메모리 832Mi, 18083 응답을 확인했다. 최종 검증 줄은 화면 밖이었다.

## Phase 2-2 · Pod 교체 후 추론 복구

AI가 교체 전 1/1을 확인하고 로컬 LLM Pod 한 개를 삭제했다. 같은 ReplicaSet이 bqp2c 대신 UID가 다른 tfng9를 생성했다. 삭제 명령 시작 기준 0.08초에 Pending, 0.98초에 Running이지만 Ready=False, 4.19초에 Ready=True를 관찰했다. 이후 18083에서 1/1 통과했다. 기존 두 비용 탐지 Pod는 유지됐다.

조회만 하려면 `./scripts/kserve-recovery.sh`를 실행한다. 재현하려면 `./scripts/kserve-recovery.sh --replace`를 실행한다. 복제본이 하나라 일시적으로 요청이 실패할 수 있다. 약 0.4초 간격으로 확인하므로 일부 상태는 생략될 수 있다. 측정치는 한 번의 준비 시간이며 실제 요청 중단 시간은 측정하지 않았다. 새 Pod의 RESTARTS는 해당 Pod 내부 컨테이너 재시작 횟수다.

사용자가 직접 Pod 자동 복구와 추론 검증 1/1을 확인했다.

## Phase 2-3 · 복제본 두 개로 Pod 교체 중 요청 확인

AI가 로컬 cloudbill-llm의 최소·최대 복제본을 모두 2로 변경했다. KServe 템플릿은 1개 기준이라 deploy를 다시 실행하면 1개로 돌아간다. 아래 명령은 저장소 루트에서 실행한다.

```sh
python3 scripts/kserve-ha.py --two
python3 scripts/kserve-ha.py --replace
./scripts/kserve-llm.sh check
```

--two는 준비된 엔드포인트 두 개를 기다린다. --replace는 임시 클라이언트 Pod에서 Service 이름으로 짧은 추론을 순차 요청한다. 기준 요청 4회 성공 후 LLM Pod 하나를 삭제한다. 각 요청 직전 EndpointSlice 상태로 구간을 나눈다. HTTP 200과 비어 있지 않은 모델 답변을 성공으로 세며 답변도 출력한다. 마지막 check는 별도 포트 포워딩으로 가상 청구 응답을 검증한다.

AI 실측에서 교체 전 4/4, 교체 중 10/10, 복구 후 5/5가 모두 42.50을 반환했다. 삭제 요청 시작 후 0.08초에 Ready 1개, 4.15초에 Ready 2개를 관찰했다. 요청 사이 공백, 삭제 순간 진행 중이던 요청, 노드 장애와 고부하는 검증하지 않았다. 단일 노드이므로 노드 장애 시 두 복제본 모두 영향을 받는다.

조회만 하려면 `python3 scripts/kserve-ha.py`, 실습 후 한 개로 줄이려면 `python3 scripts/kserve-ha.py --one`을 사용한다. 이전 단일 Pod 실습은 한 개로 줄인 뒤 실행한다.

사용자 직접 실행 결과는 교체 전 4/4, 교체 중 9/9, 복구 후 5/5로 총 18/18이었다. 복구 후 Ready 엔드포인트는 2개였고 18083 청구 검증도 1/1 통과했다. AI의 19건과 다른 실행이며 교체 중 표본 수는 요청 간격과 복구 시점에 따라 달라진다.

## Phase 2-4 · Argo CD로 모델 배포와 롤백

AI가 cloudbill-llm 전용 AppProject와 Application을 만들었다. 기존 cloudbill-lab은 이전 model.py가 들어 있는 ConfigMap을 참조해 Git의 v3 지원 코드와 다르다. 기존 앱은 동기화하거나 정리하지 않았다.

단일 노드 실습에서 GitHub 대신 data/llm-git의 main을 사용한다. 클러스터 내부 llm-git 서비스가 설정 전용 .git 디렉터리를 읽기 전용으로 마운트한다. git://는 인증과 암호화가 없어 로컬 실습 전용이다. 이 저장소에는 로컬 모델 경로가 들어간 model.yaml만 둔다. 외부에 공개하지 않는다. 처음 사용한 alpine/git 이미지에 daemon이 없어 Alpine 시작 시 git과 git-daemon을 설치하도록 구성했다. 재시작 시 패키지 네트워크가 필요하다.

기존 실습 환경에서 아래 명령을 순서대로 실행한다. 새 클러스터의 경우 먼저 1차 및 2차 모델 파일과 data/models/qwen05.gguf를 준비하고 ./scripts/llm-gitops.sh init으로 초기화한다.

```sh
./scripts/llm-gitops.sh status
./scripts/llm-gitops.sh upgrade
./scripts/llm-gitops.sh status
./scripts/llm-gitops.sh rollback
./scripts/llm-gitops.sh status
```

upgrade와 rollback은 가중치 해시를 확인하고 두 복제본의 배포 설정을 커밋한 후 해당 SHA의 동기화를 명시적으로 요청한다. 자동 동기화는 꺼져 있다. Synced는 Git 설정 일치, Healthy는 리소스 정상 상태다. 스크립트는 배포 교체 완료를 기다린 뒤 실제 청구 검증을 실행한다. 실패하면 상태를 확인하고 rollback을 실행한다. 이전 단계의 직접 deploy나 복제본 변경은 Git과 차이를 만든다.

AI 실측 이력은 ba7d5eb(0.5B) → b3f326d(1.5B) → f28d160(0.5B)이다. Argo CD 이력 세 건과 두 Pod의 파일 경로를 확인했다. 최초와 최종 설정의 git diff는 비어 있었다. 전환 중 연속 요청은 측정하지 않았다.

사용자가 직접 1.5B 업그레이드와 0.5B 롤백 후 각각 검증 1/1을 확인했다.

## Phase 3-1 · Prometheus 수집과 Grafana

AI가 0.5B 두 복제본에 --metrics를 GitOps로 반영했다. 신규 환경은 0.5B 상태에서 ./scripts/llm-gitops.sh metrics 실행 후 kubectl --context colima-cloudbill -n cloudbill-lab apply -k llmops/monitoring 으로 수집 서비스, ServiceMonitor와 대시보드를 설치한다. 모니터링 리소스는 Phase 4-2부터 Argo CD 앱 cloudbill-observability가 관리한다. 설정 반영에 1분 이상 걸릴 수 있다.

```sh
python3 scripts/llm-monitor.py
./scripts/kserve-llm.sh check
sleep 6
python3 scripts/llm-monitor.py
```

AI 실측에서 두 대상이 정상이고 검증 1/1 전후 누적 생성 토큰은 79에서 158로 증가했다. 모델 보고 속도는 한 Pod에서 76.678 tokens/s였다. 토큰 카운터는 Pod 재시작 시 초기화된다. 5초 수집 사이에 끝난 요청은 처리 중 지표에 잡히지 않을 수 있다. CPU는 2분 평균이라 이전 Pod가 잠시 표시될 수 있다.

Grafana UID cloudbill-llm에 패널 8개를 확인했다. 연결이 끊긴 경우 별도 터미널에서 kubectl --context colima-cloudbill -n monitoring port-forward --address 127.0.0.1 svc/lab-grafana 13031:80 을 실행하고 http://127.0.0.1:13031/d/cloudbill-llm 을 연다. 기존 Grafana 로그인이 필요하다. TTFT와 응답 지연 분포는 후속 실습에서 측정한다.

사용자 터미널 화면에서 수집 정상 2개, 누적 553토큰, 처리·대기 0건, 최근 1분 출력량 zs7j8 7.182 tok/s와 95dqp 0 tok/s를 확인했다. Grafana 화면은 미확인이다.

## Phase 3-2 · 스트리밍 지연 측정

저장소에서 `python3 scripts/llm-latency.py`를 실행한다. 임시 클라이언트 Pod에서 Service로 같은 가상 청구 요약을 순차 요청한다. 준비 요청 1회를 제외한다. 전송 시작부터 첫 비어 있지 않은 content 조각까지를 TTFT 근사값, [DONE]까지를 전체 시간으로 측정한다. 성공은 정상 종료 기준이며 내용 검증은 별도다.

AI 측정 20/20 성공. TTFT p50/p95/p99는 10.5/11.0/221.3 ms, 전체는 239.1/244.5/450.2 ms였다. 최근접 순위 방식으로 20건의 p99는 최댓값이다. 동일 입력 캐시의 영향을 받을 수 있고 두 Pod가 모두 예열됐다는 보장도 없다. 실제 운영 지연이나 동시 부하 결과로 해석하지 않는다.

사용자가 Phase 3-2 순차 요청 20/20 성공을 확인했다.

## Phase 3-3 · 동시 요청 부하 테스트

저장소에서 `python3 scripts/llm-latency.py --load` 실행. 임시 Pod에서 같은 프롬프트로 준비 4회를 제외하고, 동시 작업자 수를 1→2→4→8로 늘린다. 단계마다 40건을 보내며 작업자는 응답을 마치면 다음 요청을 시작한다. 성공률 90% 미만이면 중단한다. 처리량은 성공 건수를 단계 소요 시간으로 나눈 값이다.

AI 측정 결과 (단일 K3s 노드, Qwen 0.5B CPU 복제본 2개, 지연 단위 ms)

| 동시 | 성공 | 초당 건수 | TTFT p50/p95/p99 | 전체 p50/p95/p99 |
|---:|---:|---:|---|---|
|1|40/40|4.02|10.7 / 12.5 / 18.9|243.1 / 272.7 / 363.6|
|2|40/40|4.87|18.6 / 371.0 / 389.5|435.5 / 789.6 / 816.0|
|4|40/40|5.45|30.5 / 406.8 / 520.7|506.5 / 1389.5 / 1391.4|
|8|40/40|7.16|52.2 / 1035.6 / 1096.4|1051.0 / 1672.5 / 2106.2|

160건은 스트림 종료 기준이다. 별도 청구 검증 1/1, 두 Pod 재시작 0회, 임시 Pod 삭제 확인. 종료 직후 Prometheus 1분 구간의 Pod별 최대 대기 수는 0이었다. 5초마다 수집해 짧은 대기를 놓칠 수 있다. 단계별 40건의 p99는 최댓값이며 동일 입력 반복에 따른 캐시 영향이 있다. 병목 원인과 지속 가능 용량은 미확정이다.

사용자가 Grafana에서 160건 성공과 동시 4개부터 전체 p95 1초 초과를 확인했다.

## Phase 3-4 · Alertmanager 경보 발생과 해제

`llmops/alerts/local.yaml`을 monitoring 네임스페이스에 적용하면 Alertmanager 1개, 경보 수신기 cloudbill-notify, 규칙 3개가 생긴다. Prometheus의 alerting 대상은 처음에 `kubectl patch`로 cloudbill-alertmanager를 가리키게 했고, Phase 4-2에서 Helm 설정값으로 옮겼다. team=cloudbill-llm 경보만 수신기로 보내고 나머지는 버린다. 수신기는 받은 경보를 로그 한 줄로 남긴다.

| 규칙 | 조건 |
|---|---|
| CloudBillLLMScrapeLoss | LLM 수집 정상 대상 2개 미만이 1분 지속 |
| CloudBillLLMQueue | 대기 요청이 30초 지속 |
| CloudBillLLMDrill | cloudbill-lab에 configmap llm-alert-drill이 있으면 5초 뒤 발생 (실습용) |

```sh
./scripts/llm-alert.sh demo     # 실습 configmap 생성 → firing 수신 → 삭제 → resolved 수신
./scripts/llm-alert.sh status   # 지금까지 받은 경보
```

실제 서비스를 멈추지 않고 경보 경로 전체를 확인하려고 연습용 규칙을 따로 뒀다. Prometheus가 새 Alertmanager를 찾기까지 설정 재적재로 약 1분 걸린다. AI 실행에서 firing과 resolved를 받아 약 59초에 종료했고, 실제 규칙 두 개는 오류 없이 inactive였다. 외부 알림(Slack 등)은 연결하지 않았다.

사용자 터미널에서 demo의 firing·resolved와 status의 실습 기록 3회를 확인했다.

## Phase 3-5 · OpenTelemetry 분산 추적

`llmops/tracing/tempo.yaml`을 monitoring 네임스페이스에 적용하면 Tempo 3.1.2 한 개(OTLP HTTP 4318, 조회 3200)와 Grafana 데이터 소스 Tempo가 생긴다. 저장소는 emptyDir라 Pod 재시작 시 trace가 사라진다. OpenTelemetry Java agent 2.34.0은 저장소 밖 `../work/otel/`에 두고 스크립트가 SHA-256을 확인한다.

```sh
./scripts/llm-trace.sh
```

LLM Service와 Tempo로 port-forward한 뒤 agent를 붙인 localDemo --kserve를 실행하고, Tempo에서 이번 실행 trace를 찾아 span을 출력한다. Java 코드는 바꾸지 않았다. `OTEL_INSTRUMENTATION_METHODS_INCLUDE`로 LocalSummary의 main, request, validate를 span으로 만들고, HTTP 호출(POST)은 agent가 자동 계측한다. build.gradle의 localDemo는 OTEL_JAVAAGENT가 있을 때만 agent를 붙인다.

AI 실행 5회, 전체 1,271~1,345 ms. 한 예시는 main 1,318 / request 1,208 / POST 1,157 / validate 2.3 ms로 전체 시간의 약 88%가 LLM 응답 대기였다. llama.cpp 서버는 trace를 보내지 않아 서버 내부 단계(대기열, 토큰 생성)는 나뉘지 않는다.

### SQL 조회까지 포함한 trace

```sh
./scripts/llm-trace.sh sql
```

KServe LLM을 18080으로 연결하고 local-sql-demo를 실행한다. AiSummary.run을 시작점으로, MySQL 조회(JDBC 자동 계측), 급증 건별 LLM 요청, 검증이 한 trace에 담긴다. agent는 build.gradle에서 모든 JavaExec 작업(bootRun 포함)에 붙는다. 실행할 때마다 data/reports의 11월 local 리포트를 갱신한다.

AI 실행 결과 항목 3/3, 대조 12/12, span 25개, 전체 3,167 ms. SQL 조회 6건은 처음 48 ms 안에 끝났고, LLM 요청 3건(1,121 / 962 / 955 ms)이 차례로 실행돼 전체의 약 96%를 차지했다. 검증은 6.8 ms였다. 요청이 순차라 복제본 2개를 동시에 쓰지 못한다. Prepare/Execute statement는 MySQL 드라이버 단계라 SELECT와 겹쳐 보인다. 앱 시작 때 연결 준비 조회는 별도 trace로 남는다.

Grafana Explore에서 TraceQL `{ resource.service.name = "cloudbill-guard" }`로 목록을 보고 trace를 연다. 사용자가 Grafana에서 trace 5건과 span 4개 타임라인을 확인했다.

## Phase 4-1 · LLM 요청 병렬화

Phase 3-5 trace에서 LLM 요청 3건이 차례로 실행돼 전체의 약 96%를 차지했다. LocalSummary.ask가 요청을 2건씩 동시에 보내도록 바꿨다(PARALLEL = 2, 복제본 수와 같음). 결과는 입력 순서대로 모으고, 한 건이 실패하면 나머지를 취소한 뒤 원래 오류 종류(연결 실패, 시간 초과, JSON 오류)로 알린다. 장애 테스트 6건과 전체 테스트가 통과했다.

```sh
./scripts/llm-trace.sh sql        # 앱 → Service port-forward (Pod 1대에 연결)
./scripts/llm-trace.sh sql-both   # 앱 → scripts/rr-proxy.py → Pod 2대에 연결을 번갈아
```

AI 측정 (각 3~4회, 11월 급증 3건, 매번 3/3·12/12 통과)

| 조건 | 전체 시간 | LLM 요청 1건 |
|---|---|---|
| 순차, Pod 1대 | 3,167 / 3,213 / 3,304 / 3,403 ms | 약 0.96초 |
| 2건 동시, Pod 1대 | 3,015 / 3,082 / 3,146 ms | 약 1.93초 |
| 2건 동시, Pod 2대 | 2,272 / 2,329 / 2,422 ms | 약 1.15초 |

Pod 1대에 동시에 보내면 각 요청이 약 2배로 느려져 이득이 약 6%에 그쳤다. kubectl port-forward는 Service를 지정해도 Pod 하나에만 연결되므로, 로그로 보니 요청이 모두 한 Pod로 갔고 다른 Pod는 0건이었다. rr-proxy로 연결을 두 Pod에 나누자 4건과 5건으로 분산됐고 중간값 기준 약 3.26초에서 2.33초로 약 29% 줄었다. 두 Pod가 같은 노드(colima VM CPU 5개)를 나눠 써서 요청 1건은 순차일 때보다 약 20% 느렸다. 급증이 3건이라 마지막 1건은 혼자 실행된다. rr-proxy는 Service 부하 분산을 로컬에서 흉내 내는 실습 도구이며, 클러스터 안 클라이언트는 Service가 분산한다.

### 사용자 직접 측정 (2026-12-23)

사용자가 `./scripts/llm-trace.sh sql`과 `sql-both`를 번갈아 두 번씩 직접 실행했다. 두 조건 모두 요청을 2건씩 동시에 보내며, LLM Pod를 1대 쓰는지 2대 쓰는지만 다르다. 아래 값은 Tempo에 저장된 trace에서 읽었다.

| 회차 | Pod 1대 전체 | Pod 2대 전체 | LLM 응답 대기 비율 (1대 / 2대) |
|---|---|---|---|
| 1회 (클러스터 시작 직후) | 4,338 ms | 2,380 ms | 97.5% / 95.3% |
| 2회 | 3,189 ms | 2,495 ms | 96.3% / 95.2% |

LLM 응답 대기는 첫 요청 시작부터 마지막 요청 종료까지의 시간이다. Pod 로그에서 `sql`은 3건 모두 한 Pod로, `sql-both`는 두 Pod로 나뉘어 간 것을 확인했다. 마지막 실행의 검증은 3/3·12/12였다. 1회는 클러스터를 켠 직후라 2회(약 3.2초 → 2.5초, 약 22% 감소)를 대표값으로 쓴다. 조건별 두 번만 측정했다. 위 표의 3.26초는 요청을 하나씩 보내던 이전 코드의 값이라 이 측정과 조건이 다르다.

## Phase 4-2 · 모니터링 설정 GitOps화

Phase 3에서 손으로 적용한 지표 수집, 경보, 추적 설정을 Argo CD 앱 cloudbill-observability가 GitHub main에서 자동 동기화한다.

| 대상 | 관리 방식 | 파일 |
|---|---|---|
| LLM 지표 수집, 대시보드 (cloudbill-lab) | Argo CD | llmops/monitoring |
| Alertmanager, 수신기, 경보 규칙 (monitoring) | Argo CD | llmops/alerts |
| Tempo, Grafana 데이터 소스 (monitoring) | Argo CD | llmops/tracing |
| kube-prometheus-stack (Prometheus, Grafana, 오퍼레이터) | Helm 릴리스 lab | llmops/helm/kube-prometheus-stack.yaml |

`llmops/observability`가 세 폴더를 묶고, 폴더마다 kustomization에 네임스페이스를 적었다. 앱은 prune과 selfHeal을 켜서 Git에서 지운 리소스는 지우고 클러스터에서 바뀐 것은 되돌린다. default 프로젝트는 cloudbill-lab만 허용하므로 전용 AppProject를 만들고 저장소 하나, 네임스페이스 두 곳, 리소스 7종만 허용했다. 신규 환경에서는 다음을 실행한다.

```sh
helm --kube-context colima-cloudbill -n monitoring upgrade --install lab kube-prometheus-stack-96.9.1.tgz -f llmops/helm/kube-prometheus-stack.yaml
kubectl --context colima-cloudbill -n argocd apply -f llmops/gitops/observability.yaml
```

Helm 설정값은 저장소에 없었으므로 설치된 릴리스의 값을 옮기고, 수동 patch를 `prometheus.prometheusSpec.alertingEndpoints`로 바꿨다. 업그레이드 전에 렌더링 결과를 비교해 alerting 추가 외 변경이 없음을 확인했다. Grafana 관리자 비밀번호는 차트가 기존 Secret을 조회해 유지했고, 설정 변경으로 Grafana Pod가 한 번 재시작됐다. 앱 등록 전 `kubectl diff -k llmops/observability`가 차이 0이었고, 등록 후 13개 리소스가 Synced·Healthy였으며 기존 Pod는 재시작되지 않았다.

AI 확인: PrometheusRule을 지우자 1초 만에 다시 생성됐다. 삭제 직후 Prometheus가 규칙을 다시 읽으며 발생 중이던 실습 경보의 상태를 잃었고, resolved는 Alertmanager의 종료 예정 시각(약 4분 뒤)에 도착했다. 이후 `./scripts/llm-alert.sh demo`는 정상적으로 firing과 resolved를 받았다. kube-prometheus-stack 자체는 아직 Argo CD가 관리하지 않는다.

### cloudbill-lab 앱 OutOfSync 정리

수동 동기화 앱 cloudbill-lab은 b9b8eff 이후 동기화되지 않아 OutOfSync였다. 이후 클러스터에 영향을 주는 변경은 mlops/model.py의 v3 계산 추가와 쓰지 않는 import 삭제뿐이고 운영 서비스는 MODEL_VERSION v1이다. 동기화 전에 math 사용이 없음, cloudbill-v3-eval이 별도 ConfigMap(cloudbill-v3-eval-code)을 씀, mlops 단위 테스트 5건 통과를 확인했다. 고정 시드 입력 200건을 동기화 전후 운영 서비스에 보내 응답 JSON이 완전히 같음을 확인했다(v1, 이상 판정 138건). 이전 코드 ConfigMap은 어떤 Pod도 쓰지 않음을 확인한 뒤 그 리소스만 prune했다. 이후 Argo CD 앱 cloudbill-lab, cloudbill-llm, cloudbill-observability가 모두 Synced·Healthy다. mlops 단위 테스트는 CI에 포함돼 있지 않다.

## Phase 4-3 · KServe에서 0.5B와 1.5B 비교

운영 0.5B(cloudbill-llm)는 그대로 두고 1.5B를 GitOps 밖 실험용 InferenceService cloudbill-llm-15로 띄워 2차 실습의 compareLocal을 그대로 돌렸다. 매니페스트는 llmops/qwen.yaml.in에서 이름과 모델 경로만 바꾼다. 요청·제한(CPU 1/2, 메모리 1Gi/2Gi)은 같다.

```sh
./scripts/llm-ab.sh deploy    # 1.5B 생성 (SHA-256 확인)
./scripts/llm-ab.sh compare   # 같은 5개 사례를 번갈아 보내고 kubectl top 출력
./scripts/llm-ab.sh delete    # 1.5B 삭제
```

KServe의 llama.cpp는 모델 이름을 /model.gguf처럼 경로와 함께 알려 줘서, compareLocal의 모델 확인을 파일 이름 비교로 바꿨다.

AI 측정 2회 (준비 요청 제외, 사례마다 먼저 호출하는 모델을 번갈아)

| | 검증 통과 | 평균 응답 | 실행 중 메모리 | 메모리 제한 대비 |
|---|---|---|---|---|
| 0.5B | 5/5, 5/5 | 1,204 / 1,083 ms | 약 370 Mi (응답한 Pod) | 약 18% |
| 1.5B | 5/5, 5/5 | 2,214 / 2,014 ms | 약 1,640 Mi | 약 80% |

1.5B는 약 1.85배 느리고 메모리를 약 4.4배 썼으며 검증 결과와 선택한 가설은 0.5B와 모두 같았다. 이 사례들에서는 큰 모델의 이득이 보이지 않아 운영 모델은 0.5B를 유지한다. 1.5B는 메모리 제한 2Gi의 약 80%를 써서 동시 요청이나 긴 입력에서 OOM 위험이 있다. 응답 문구가 선택지로 제한돼 있고 사례가 5개뿐이라 품질 차이를 가려낼 수 있는 실험은 아니다. 로컬 비교(700 / 1,198 ms)보다 둘 다 느린 것은 Pod CPU 제한 2개와 port-forward 경유 때문으로 보이며 원인은 따로 측정하지 않았다. 0.5B 쪽은 port-forward가 한 Pod에만 연결돼 다른 Pod(약 850 Mi)는 요청을 받지 않았다.

## 재확인 · 남은 실습 4개 (2026-12-22)

사용자 요청으로 AI가 대신 실행했다. 클러스터 Pod 26개 정상, 로컬 MySQL 접속 가능을 먼저 확인했다. 각 1회 측정이다.

| 실습 | 12/21 | 12/22 |
| --- | --- | --- |
| `llm-trace.sh sql` (Pod 1대) | 3,167ms, span 25개, LLM 약 96% | 4,270ms, span 25개, SQL 구간 약 62ms, LLM 약 96.5%, 검증 3/3·12/12 |
| `llm-trace.sh sql-both` (Pod 2대) | 2,272~2,422ms | 2,351ms (sql 대비 약 45% 단축), 검증 3/3·12/12 |
| 자동 복구 (PrometheusRule 삭제) | 1초 | 0.7초, UID 바뀜, 규칙 3개 그대로, 앱 Synced·Healthy |
| `llm-ab.sh compare` | 0.5B 1,204ms · 1.5B 2,214ms, 둘 다 5/5 | 0.5B 1,164ms · 1.5B 2,185ms (1.88배), 둘 다 5/5. 메모리 1.5B 1,670Mi |

sql 1회가 12/21보다 약 1.1초 느렸다. 원인은 확인하지 않았다(클러스터 재시작 직후 1회 측정). 자동 복구 전 경보 확인에서 경보 이름 대소문자를 잘못 써 처음 검사가 무효였고, 삭제 직후 다시 확인해 CloudBill 경보가 없었고 규칙 3개가 모두 ok임을 확인했다. 실험용 cloudbill-llm-15는 비교 후 삭제했다. 결론(운영 0.5B 유지, LLM 대기가 병목)은 바뀌지 않는다.

# CloudBill Guard | 비용 급증 탐지 모델 서빙

> **[v3 오탐 개선과 KServe 검증](../docs/model-evaluation/v3.md)** · 별도 가상 데이터에서 v1 대비 일별 오탐이 84.2% 줄었습니다. 급증 150건 중 v1은 149건, v3는 146건을 탐지했습니다.

기존 SQL A1과 같은 가상 CUR의 Usage 비용을 계정·서비스·UTC 일자별로 합산한다. 연속된 8일이 있을 때만 앞 7일로 마지막 날을 평가한다. 식별자는 전송하지 않는다. 기존 Java 앱과 별도로 실행하며 SQL 결과를 대체하지 않는다.

## 모델 선택과 한계

- MODEL_VERSION=v3은 직전 7일 중앙값의 2.5배 이상이면서 증가액이 0.5달러 이상인 경우 경고한다. v3의 score는 실제 증가액을 필요한 증가액으로 나눈 값이다. 경계값은 1이며 v1·v2 점수와 직접 비교하지 않는다. 기본 버전은 v1이다.

[오프라인 성능 비교와 재현 방법](../docs/model-evaluation/README.md) · 가상 데이터 50세트에서 급증 사건별 탐지율과 일별 오탐을 비교했다.

- v1은 평균과 모집단 표준편차, v2는 중앙값과 1.4826 × 중앙절대편차(MAD)를 사용한다. 과거 급증이 기준선을 끌어올리는 문제를 살펴보기 위한 두 통계 모델이다.
- 표준화 분모는 산포, 기준값의 5%, 0.1달러 중 최댓값이다. 점수 3 이상이고 증가액 0.5달러 이상이면 급증으로 본다. 임계값은 실습용이다. 음수와 결측치는 지원하지 않는다.
- 10달러 6일, 100달러 하루 뒤 25달러가 들어오면 v1은 정상, v2는 급증으로 판단한다. 실제 사용량이 계속 증가한 경우 v2가 과민할 수 있다. 기존 SQL의 탐지율을 이 모델의 성능으로 해석할 수 없다.

## 로컬 재현 (mlops 디렉터리, Python 3.12 이상 권장)

```sh
python3 -B -m unittest -v
MODEL_VERSION=v1 python3 -B model.py
```

다른 터미널에서 실행한다.

```sh
curl -fsS -H 'Content-Type: application/json' -d '{"instances":[[10,10,10,10,10,10,100,25]]}' http://127.0.0.1:8080/v1/models/cloudbill:predict
curl -fsS http://127.0.0.1:8080/metrics
# 프로젝트 생성기의 가상 청구 CSV를 사용하는 경우 파일 경로를 지정한다.
python3 windows.py /path/to/fake_billing.csv | while IFS= read -r batch; do
  curl -fsS -H 'Content-Type: application/json' -d "$batch" http://127.0.0.1:8080/v1/models/cloudbill:predict || break
done
```

2026-12-21 로컬 테스트 4개 통과. 그룹 분리와 누락일, 정상·급증, 잘못된 값, HTTP 응답 및 지표를 확인했다. 테스트가 버전별로 로컬 서버를 다시 열어 동일 입력에 정상 → 급증 → 정상을 확인했다. 이는 배포 롤백 테스트가 아니다.

## K3s 클러스터 배포와 복구

[단계별 결과 · Argo CD 이력 · 추론 응답 · Prometheus 쿼리](../docs/kserve/README.md)

1. kustomize build . 로 코드 ConfigMap 이름과 InferenceService의 참조가 같은지 확인한다.
2. 격리된 실습 클러스터에 KServe Standard, Argo CD, Prometheus Operator 및 Grafana가 필요하다. 인증 없는 단일 프로세스 실습 서버이므로 외부 노출을 차단한다. Prometheus의 ServiceMonitor 선택 레이블 및 네임스페이스, Grafana 사이드카의 grafana_dashboard 레이블과 네임스페이스 범위를 맞춘다. 사이드카 없이 cloudbill.json을 가져와도 된다.
3. 변경을 Git에 올린 뒤 application.yaml의 저장소와 브랜치를 실제 게시 위치에 맞춘다. 실습 컨텍스트에서만 Application을 등록하고 Argo CD에서 수동 Sync한다. application.yaml 자체는 Kustomization에 포함되지 않는다.
4. cloudbill-lab 네임스페이스의 cloudbill-predictor 서비스의 80번 포트를 로컬 8080으로 포워딩 후 위 요청을 반복한다. Prometheus Targets에서 수집 상태를 확인한다. Grafana에서 버전별 5분 구간 p95와 성공·거부 요청률을 비교한다. 지연시간은 배치 계산 시간이며 네트워크와 JSON 파싱은 제외한다.
5. Argo CD Application의 spec.source.kustomize.patches에 [동기화 이력](../docs/kserve/history.json)의 두 번째 항목에 기록된 패치를 적용해 MODEL_VERSION을 v2로 바꾸고 수동 동기화한다. 새 파드가 준비되면 포트 포워딩을 다시 연결하고 같은 입력으로 판정을 비교한다. 추가한 패치를 제거하고 재동기화해 v1 버전과 응답이 모두 돌아오는지 확인한다.

# CloudBill Guard | KServe 배포와 복구 검증

2026-12-21 · 로컬 Colima 전용 노드 1대 · K3s v1.35.0+k3s1 · KServe v0.16.0 Standard · cloudbill-lab
[검증한 소스](https://github.com/yeopjoonhyun/aws-cloudbill-guard/tree/b9b8effbfbda9dfcbc5cc9e04ef12f1b76bf250e/mlops)

[Argo CD 이력(UTC)](history.json) · [배치별 결과와 응답 예시](responses.txt) · [Grafana 조회 및 Prometheus 쿼리 결과](prometheus.txt)

## 무엇을 검증했나

GitHub의 같은 커밋을 사용하고 Argo CD Application의 Kustomize 패치로 MODEL_VERSION만 v2로 변경했다. 패치를 제거한 뒤 재동기화해 원본 v1을 복구했다. Git 커밋을 되돌린 실험은 아니다. 각 단계에서 KServe Ready=True, Argo CD Synced 및 Healthy를 확인했다.

| 동기화 시각 (한국) | 모델 | 과거 7일 기준 비용 | 오늘 25달러 판정 | HTTP 200 | 잘못된 입력 HTTP 400 |
|---|---|---:|---|---:|---:|
| 15:42:20 | v1 평균 | 22.86달러 | 정상 | 30 | 1 |
| 15:43:26 | v2 중앙값 | 10달러 | 급증 | 60 | 2 |
| 15:44:00 | v1 복구 | 22.86달러 | 정상 | 30 | 1 |

KServe predictor 서비스에 로컬 포트 포워딩 후 POST /v1/models/cloudbill:predict로 요청했다. 각 정상 요청은 세 가지 가상 사례를 포함했다. 첫 사례는 직전 6일 각 10달러, 어제 100달러, 오늘 25달러다. 나머지 두 사례는 7일간 10달러에서 오늘도 10달러인 경우와 오늘 35달러인 경우로, 모든 단계에서 각각 정상과 급증으로 판정했다. 잘못된 입력은 빈 배열이다. 단계별 응답을 검사했으며 전환 중 무중단이나 탐지 정확도를 측정한 실험은 아니다.

## 관측과 한계

Prometheus ServiceMonitor 수집 대상 up=1. Grafana API에서 cloudbill-guard 대시보드를 조회하고 등록된 패널 3개의 PromQL을 Prometheus에 실행했다. v2의 5분 구간 배치 계산 p95 추정치는 0.95ms였다. 최소 히스토그램 경계가 1ms이므로 정밀 실측값으로 해석할 수 없다. 네트워크와 JSON 파싱은 제외한다.

초기 동기화 과정에서 Argo CD의 default 프로젝트가 없어 실습 저장소와 대상 네임스페이스로 제한한 프로젝트를 만들었다. 이어 KServe 웹훅이 준비되지 않아 동기화가 실패했다. 엔드포인트가 준비된 뒤 서버 측 dry-run과 Argo CD 새로고침 및 재동기화로 해결했다. 클러스터 내부 서비스로 검증했으며 외부 인그레스, AWS EKS·IAM, GPU 서빙은 포함하지 않았다.

## 같은 입력으로 확인하기

[배포 절차](../../mlops/README.md)를 따라 모델을 준비한다. 실습 컨텍스트 이름을 확인한 뒤 각 단계에서 아래 포트 포워딩을 새로 시작한다.

```sh
kubectl --context colima-cloudbill -n cloudbill-lab get isvc,pods
kubectl --context colima-cloudbill -n cloudbill-lab port-forward svc/cloudbill-predictor 8080:80
```

다른 터미널에서 아래 명령을 실행한다. 이 블록을 최초 v1에서 한 번, v2에서 두 번, 복구한 v1에서 한 번 실행하면 위 표와 같은 요청 수가 된다. 각 반복에서 HTTP 상태, 버전과 세 사례의 판정을 검사한다.

```sh
MODEL_VERSION=v1 python3 - <<'PY'
import json
import os
from http.client import HTTPConnection

version = os.environ["MODEL_VERSION"]  # v2 단계에서는 위 환경 변수도 v2로 변경
assert version in ("v1", "v2")
def post(rows):
    conn = HTTPConnection("127.0.0.1", 8080, timeout=8)
    try:
        conn.request("POST", "/v1/models/cloudbill:predict",
                     json.dumps({"instances": rows}), {"Content-Type": "application/json"})
        response = conn.getresponse()
        return response.status, json.load(response)
    finally:
        conn.close()

for _ in range(30):
    code, result = post([[10]*6+[100,25], [10]*8, [10]*7+[35]])
    assert code == 200 and result["version"] == version
    assert [p["anomaly"] for p in result["predictions"]] == [version == "v2", False, True]
assert post([[]])[0] == 400
print("30 x 200, 1 x 400", result)
PY
```

Prometheus에서는 15초 수집 간격을 고려해 요청 전후 샘플이 쌓인 뒤 [패널 쿼리](prometheus.txt)를 실행한다. v2 요청 두 묶음은 같은 파드에서 실행했으므로 수집된 누적 요청 수는 60이다.

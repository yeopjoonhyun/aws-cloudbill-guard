#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
cluster=(kubectl --context colima-cloudbill -n cloudbill-lab)
selector=serving.kserve.io/inferenceservice=cloudbill-llm
"${cluster[@]}" get pods -l "$selector"
if [[ ${1:-} != --replace ]]; then
    echo "조회만 완료. --replace 옵션은 로컬 LLM Pod 한 개를 삭제해 자동 복구를 시험합니다."
    exit 0
fi
python3 - <<'PY'
import json, subprocess, time
def kube(*args):
    return subprocess.check_output(["kubectl","--context","colima-cloudbill","-n","cloudbill-lab",*args],text=True,timeout=15)
def pods():
    return json.loads(kube("get","pods","-l","serving.kserve.io/inferenceservice=cloudbill-llm","-o","json"))["items"]
def ready(p):
    return not p["metadata"].get("deletionTimestamp") and any(
        c["type"]=="Ready" and c["status"]=="True" for c in p["status"].get("conditions",[]))
def owner(p):
    return next((o for o in p["metadata"]["ownerReferences"] if o.get("controller")), {})
before=pods()
if len(before)!=1 or not ready(before[0]):
    raise SystemExit("준비된 Pod가 정확히 하나일 때만 진행합니다.")
old=before[0]
rs=owner(old)
if rs.get("kind")!="ReplicaSet" or not rs["name"].startswith("cloudbill-llm-predictor-"):
    raise SystemExit("예상한 ReplicaSet이 아닙니다.")
start=time.monotonic()
print(kube("delete","pod",old["metadata"]["name"],"--wait=false"),flush=True)
last=None
while time.monotonic()-start < 180:
    for p in pods():
        if p["metadata"]["uid"]==old["metadata"]["uid"] or owner(p).get("uid")!=rs["uid"]:
            continue
        state=(p["metadata"]["name"],p["status"]["phase"],ready(p))
        if state!=last:
            print(f'{time.monotonic()-start:.2f}초 {state[0]} {state[1]} Ready={state[2]}',flush=True)
            last=state
        if state[2]:
            raise SystemExit(0)
    time.sleep(.4)
raise SystemExit("180초 내 새 Pod 준비를 확인하지 못했습니다.")
PY
./scripts/kserve-llm.sh check

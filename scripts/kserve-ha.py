#!/usr/bin/env python3
"""Single-node KServe availability drill. Only --replace deletes a predictor Pod."""
import json
import subprocess
import sys
import time
import uuid

K = ["kubectl", "--context", "colima-cloudbill", "-n", "cloudbill-lab"]
SERVICE = "cloudbill-llm-predictor"
PROBE = """
import json, urllib.request
payload = {"messages":[{"role":"user","content":"Reply with just the number 42.50"}],
           "temperature":0,"max_tokens":16}
req = urllib.request.Request("http://cloudbill-llm-predictor/v1/chat/completions",
                            json.dumps(payload).encode(), {"Content-Type":"application/json"})
try:
    with urllib.request.urlopen(req, timeout=5) as r:
        text = json.load(r)["choices"][0]["message"]["content"].strip()
        print(r.status, bool(text), repr(text))
except Exception as e:
    print(type(e).__name__, str(e))
"""

def kube(*args):
    return subprocess.check_output(K + list(args), text=True, timeout=75).strip()

def endpoints():
    data = json.loads(kube("get", "endpointslice", "-l", "kubernetes.io/service-name="+SERVICE, "-o", "json"))
    return {e["targetRef"]["name"] for s in data["items"] for e in s["endpoints"]
            if e["conditions"].get("ready") and e["targetRef"]["name"].startswith(SERVICE+"-")}

def wait_pair():
    for _ in range(120):
        names = endpoints()
        if len(names) == 2:
            return names
        time.sleep(1)
    sys.exit("Ready 엔드포인트 2개 확인 실패")

def drill(client):
    original = wait_pair()
    target = sorted(original)[0]
    start = None
    counts = {key: [] for key in ("교체 전", "교체 중", "복구 후")}
    for _ in range(60):
        active = endpoints()
        if start is None and len(counts["교체 전"]) == 4:
            if active != original or not all(counts["교체 전"]):
                sys.exit("기준 상태가 불안정해 교체 중단")
            start = time.monotonic()
            print(kube("delete", "pod", target, "--wait=false"))
            active = endpoints()
        phase = "교체 전" if start is None else "복구 후" if len(active)==2 and target not in active else "교체 중"
        stamp = "-" if start is None else f"{time.monotonic()-start:.2f}s"
        result = kube("exec", client, "--", "python", "-c", PROBE)
        counts[phase].append(result.startswith("200 True "))
        print(stamp, phase, "Ready", len(active), result, flush=True)
        if len(counts["복구 후"]) == 5:
            break
        time.sleep(.2)
    print("복구 후", sorted(endpoints()))
    for label, values in counts.items():
        print(label, f"{sum(values)}/{len(values)}")
    if len(counts["복구 후"]) != 5 or not counts["교체 중"] or not all(map(all, counts.values())):
        sys.exit("실패 또는 표본 부족. 위 기록을 확인하세요.")

mode = sys.argv[1:]
if mode in (["--one"], ["--two"]):
    n = 1 if mode == ["--one"] else 2
    patch = {"spec":{"predictor":{"minReplicas":n,"maxReplicas":n}}}
    print(kube("patch","isvc","cloudbill-llm","--type=merge","-p",json.dumps(patch)))
    if n == 2:
        print(sorted(wait_pair()))
elif mode == ["--replace"]:
    print("시작", sorted(wait_pair()))
    client = "llm-probe-"+uuid.uuid4().hex[:8]
    print(kube("run",client,"--image=python:3.12-slim","--image-pull-policy=IfNotPresent",
               "--restart=Never",'--overrides={"spec":{"automountServiceAccountToken":false,"activeDeadlineSeconds":300}}',
               "--command","--","sleep","300"))
    try:
        kube("wait","--for=condition=Ready","pod/"+client,"--timeout=60s")
        drill(client)
    finally:
        kube("delete","pod",client,"--wait=false","--ignore-not-found")
else:
    print("Ready", sorted(endpoints()), "옵션 --one / --two / --replace")

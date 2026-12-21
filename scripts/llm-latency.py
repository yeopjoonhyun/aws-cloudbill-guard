"""Sequential or concurrent streaming latency from a temporary in-cluster client."""
import json
import math
import subprocess
import sys
import time
import urllib.request
import uuid
from pathlib import Path

def measure():
    body = {"stream": True, "temperature": 0, "max_tokens": 96,
            "messages": [{"role":"user","content":"AmazonEC2 비용이 평균 10 USD에서 42.50 USD로 증가했다. 한국어 한 문장으로 요약해."}]}
    req = urllib.request.Request("http://cloudbill-llm-predictor/v1/chat/completions",
                                 json.dumps(body).encode(), {"Content-Type":"application/json"})
    first = None
    finish = None
    start = time.perf_counter()
    with urllib.request.urlopen(req, timeout=30) as stream:
        for line in stream:
            now = time.perf_counter()
            if not line.startswith(b"data:"):
                continue
            data = line[5:].strip()
            if data == b"[DONE]":
                if first is None or finish != "stop":
                    raise ValueError(f"불완전한 응답 {finish}")
                return (first-start)*1000, (now-start)*1000
            for choice in json.loads(data)["choices"]:
                if first is None and choice.get("delta", {}).get("content"):
                    first = now
                finish = choice.get("finish_reason") or finish
    raise ValueError("스트림 종료 신호 누락")

def benchmark():
    rows = []
    for i in range(21):
        try:
            pair = measure()
        except Exception as error:
            print(i, "실패", error)
            continue
        print(i or "준비", "TTFT %.1f ms  전체 %.1f ms" % pair)
        if i:
            rows.append(pair)
    print(f"성공 {len(rows)}/20")
    for label, values in zip(("TTFT", "전체"), zip(*rows)):
        ordered = sorted(values)
        print(label, *(f"p{p} {ordered[math.ceil(len(rows)*p/100)-1]:.1f} ms" for p in (50,95,99)))
    if len(rows) != 20:
        sys.exit(1)

def load_test():
    from concurrent.futures import ThreadPoolExecutor

    def attempt(_):
        try:
            return measure()
        except Exception as error:
            print("실패", type(error).__name__, str(error))
            return None

    count = 40
    with ThreadPoolExecutor(max_workers=2) as pool:
        list(pool.map(lambda _: measure(), range(4)))
    failed = 0
    for concurrency in (1, 2, 4, 8):
        with ThreadPoolExecutor(max_workers=concurrency) as pool:
            start = time.perf_counter()
            rows = [r for r in pool.map(attempt, range(count)) if r is not None]
            elapsed = time.perf_counter() - start
        failed += count - len(rows)
        print(f"동시 {concurrency} | 성공 {len(rows)}/{count} | {len(rows)/elapsed:.2f} req/s | {elapsed:.2f}s")
        for label, values in zip(("TTFT", "전체"), zip(*rows)):
            ordered = sorted(values)
            print(label, *(f"p{p} {ordered[math.ceil(len(rows)*p/100)-1]:.1f} ms" for p in (50,95,99)))
        if len(rows) < count * 0.9:
            sys.exit("성공률 90% 미만으로 중단")
        time.sleep(1)
    if failed:
        sys.exit(f"총 {failed}건 실패")

if __name__ == "__main__":
    if sys.argv[1:] not in ([], ["--load"]):
        sys.exit("usage: python3 scripts/llm-latency.py [--load]")
    if sys.argv[0] == "-c":
        load_test() if sys.argv[1:] == ["--load"] else benchmark()
    else:
        k = ["kubectl","--context","colima-cloudbill","-n","cloudbill-lab"]
        name = "llm-latency-" + uuid.uuid4().hex[:8]
        subprocess.run(k+["run",name,"--image=python:3.12-slim","--image-pull-policy=IfNotPresent",
                          "--restart=Never",'--overrides={"spec":{"automountServiceAccountToken":false,"activeDeadlineSeconds":300}}',
                          "--command","--","sleep","300"],check=True)
        try:
            subprocess.run(k+["wait","--for=condition=Ready","pod/"+name,"--timeout=60s"],check=True)
            subprocess.run(k+["exec",name,"--","python","-u","-c",Path(__file__).read_text(), *sys.argv[1:]],check=True)
        finally:
            subprocess.run(k+["delete","pod",name,"--grace-period=1","--ignore-not-found"],check=True)

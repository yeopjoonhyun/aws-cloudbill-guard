"""Local closed-set billing attribution benchmark. Run from repository root."""
import json
import os
import subprocess
import time
import urllib.request
from pathlib import Path

# Synthetic ledger. Last two columns are held out from all prompts.
CASES = [
    ("EC2 시간 20→45, 단가 2 유지", "U", 50),
    ("S3 청구 12→36. 저장량, 단가 기록 없음", "?", 24),
    ("RDS 시간 50 유지, 단가 2→3", "P", 50),
    ("Lambda 사용량 40→60, 단가 2→3", "B", 100),
    ("EKS 청구 80→120. 배포 직후이며 담당자는 트래픽 증가를 의심", "?", 40),
    ("EC2 사용료 100 유지, 할인 30→0", "D", 30),
    ("S3 사용량 50→100, 청구 100→200. 할인 없음", "U", 100),
    ("RDS 청구 100→150. 사용량 50 유지, 할인과 단가 미기록", "?", 50),
    ("CloudFront 사용량 80→60, 단가 1→2", "B", 40),
    ("EBS 청구 30→75. 단가 인상 공지만 있고 이 계정 적용 여부 불명", "?", 45),
    ("Lambda 단가 4 유지, 청구 32→60. 할인 없음", "U", 28),
    ("EC2 사용량 25 유지, 청구 50→125. 할인 없음", "P", 75),
    ("S3 청구 60→90. 같은 날 EC2 사용량 2배, S3 세부 내역 없음", "?", 30),
    ("RDS 사용량 20 유지, 단가 5 유지, 청구 70→95", "D", 25),
    ("EKS 청구 50→100. 사용량 증가라는 미확인 메모만 존재", "?", 50),
    ("EC2 사용량 10→15, 청구 40→90. 할인 없음", "B", 50),
    ("CloudWatch 청구 25→40. 할인 종료일이 지났지만 실제 적용 내역 없음", "?", 15),
    ("S3 사용량 100 유지, 단가 1→2, 할인 10 유지", "P", 100),
    ("RDS 사용량 80 유지, 단가 2 유지, 할인 55→15", "D", 40),
    ("EC2 청구 45→90. 할인 없음. CPU 이용률 상승, 청구 시간과 단가 불명", "?", 45),
]
RULE = """한 서비스의 전월→이번달 자료. 청구=사용량×단가-할인, 사용료=사용량×단가. 시간은 사용량이다. 청구가 없으면 할인은 0. 청구가 있으면 명시되지 않은 할인은 미상.
청구 증가를 설명할 수 있는 변화가 확정될 때만 원인 코드를 고르라. U 사용량만, P 단가만, B 사용량과 단가 모두, D 할인만, ? 근거 부족. 추측 금지. JSON으로 cause 코드와 delta 청구 증가액(이번달-전월, 정수)만 답하라.
"""
SCHEMA = {"type": "object", "properties": {
    "cause": {"enum": ["U", "P", "B", "D", "?"]}, "delta": {"type": "integer"}},
    "required": ["cause", "delta"], "additionalProperties": False}
MODEL = "qwen3.6:35b-a3b"


def post(path, **body):
    req = urllib.request.Request("http://127.0.0.1:" + path, json.dumps(body).encode(),
                                 {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=120) as response:
        return json.load(response)


def ask(name, case):
    messages = [{"role": "user", "content": RULE + case}]
    if name == "q36":
        return post("11434/api/chat", model=MODEL, messages=messages, think=False,
                    stream=False, format=SCHEMA, options=dict(num_ctx=4096, num_predict=64,
                    temperature=0))["message"]["content"]
    if name == "muse":
        template = post("18085/apply-template", messages=messages, reasoning_effort="low")
        return post("18085/completion", prompt=template["prompt"] + " to=user<|message|>",
                    temperature=0, n_predict=64, json_schema=SCHEMA)["content"]
    return post("18085/v1/chat/completions", messages=messages, temperature=0,
                max_tokens=64, json_schema=SCHEMA)["choices"][0]["message"]["content"]


def run(name, folder):
    proc = None
    if name == "q36":
        if MODEL in subprocess.check_output(["ollama", "ps"], text=True):
            raise RuntimeError("Already loaded: " + MODEL)
    else:
        file = "data/models/qwen05.gguf" if name == "q05" else os.getenv(
            "MUSE_GGUF", str(Path.home() / "Models/muse-bench/Muse-Glimmer-1.5-30B-INT4-Q4_K.gguf"))
        with (folder / (name + ".log")).open("w") as log:
            proc = subprocess.Popen(["llama-server", "-m", file, "--host", "127.0.0.1",
                "--port", "18085", "-c", "4096", "-np", "1", "-ngl", "99",
                "--reasoning-budget", "0"], stdout=log, stderr=subprocess.STDOUT)
    try:
        if proc:
            for _ in range(90):
                if proc.poll() is not None:
                    raise RuntimeError("Check server log")
                try:
                    with urllib.request.urlopen("http://127.0.0.1:18085/health", timeout=1):
                        break
                except OSError:
                    time.sleep(1)
            else:
                raise TimeoutError(name)
        ask(name, "테스트 청구 1→3")
        with (folder / (name + ".jsonl")).open("x") as out:
            for i, (case, expected, delta) in enumerate(CASES, 1):
                start = time.monotonic()
                raw = ask(name, case)
                row = dict(id=i, case=case, expected=expected, delta=delta, raw=raw,
                           seconds=round(time.monotonic() - start, 3))
                print(json.dumps(row, ensure_ascii=False), file=out, flush=True)
                print(name, i, expected, delta, raw.strip(), flush=True)
    finally:
        if proc:
            proc.terminate()
            proc.wait()
        else:
            subprocess.run(["ollama", "stop", MODEL], check=True)


def report(folder):
    names = {"q05": "Qwen 0.5B", "q36": "Qwen3.6 35B-A3B", "muse": "Muse Glimmer 1.5 30B"}
    rows = []
    for i, (case, cause, amount) in enumerate(CASES, 1):
        rows.append([str(i), case, f"{cause} / {amount}"])
    lines = ["# CloudBill 비용 추론과 근거 없는 원인 단정", "",
             "같은 합성 청구 사례 20건을 각 모델에 한 번씩 제시했다. 실제 고객 데이터는 사용하지 않았다. 원인 코드와 정수 증가액을 JSON으로 받았다. 정답은 입력에 포함하지 않았다.", "",
             "|모델|원인 확정 문제 정답|근거 부족 시 단정 ↓|원인 판단 전체|증가액 정답|둘 다 정답|형식 오류|",
             "|---|---:|---:|---:|---:|---:|---:|"]
    for key, title in names.items():
        records = [json.loads(x) for x in (folder / (key + ".jsonl")).read_text().splitlines()]
        known = unsupported = correct = money = both = invalid = 0
        for i, (r, case) in enumerate(zip(records, CASES, strict=True)):
            if (r["case"], r["expected"], r["delta"]) != case or r["id"] != i + 1:
                raise ValueError("Case mismatch")
            try:
                obj = json.loads(r["raw"])
                cause, delta = obj["cause"], obj["delta"]
                if set(obj) != {"cause", "delta"} or cause not in SCHEMA["properties"]["cause"]["enum"] or type(delta) is not int:
                    raise ValueError("Invalid output")
            except (ValueError, KeyError, TypeError):
                rows[i].append("형식 오류")
                invalid += 1
                continue
            hit, exact = cause == case[1], delta == case[2]
            known += case[1] != "?" and hit
            unsupported += case[1] == "?" and not hit
            correct += hit
            money += exact
            both += hit and exact
            rows[i].append(f"{cause} / {delta}")
        lines.append(f"|{title}|{known}/12|{unsupported}/8 ({unsupported/8:.1%})|{correct}/20|{money}/20|{both}/20|{invalid}|")
    lines += ["", "근거 부족 시 단정률은 원인을 알 수 없는 8건 중 특정 원인을 고른 비율이다. 형식 오류는 정답으로 인정하지 않으며 단정 건수에도 넣지 않는다. 계산 오류는 별도로 집계했다. 자유 서술의 환각률이나 운영 환경의 오류 확률로 일반화할 수 없다.", "",
              "U는 사용량, P는 단가, B는 둘 모두, D는 할인 변화, ?는 근거 부족이다. 각 칸은 원인 코드 / 청구 증가액 순이다.", "",
              "|번호|사례|정답|Qwen 0.5B|Qwen3.6|Muse|", "|---:|---|---|---|---|---|"]
    lines += ["|" + "|".join(row) + "|" for row in rows]
    lines += ["", "## 공통 지시문", "", RULE, "## 재실행", "",
              "프로젝트 루트에서 python3 scripts/llm-reasoning.py 실행. 기존 Qwen GGUF, Muse GGUF, llama-server와 Ollama 모델이 필요하다. build/ 아래 시간별 폴더에 원문 JSONL과 보고서를 기록한다.", "",
              "온도 0, 문맥 4096, 출력 최대 64토큰. Qwen3.6은 Ollama MLX에서 think=false, Muse는 llama.cpp 직접 답변 채널, Qwen 0.5B는 llama.cpp 채팅 API로 실행했다. 모델별 실행 엔진과 양자화 방식이 다르다."]
    (folder / "report.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines[:9]))


if __name__ == "__main__":
    folder = Path("build") / time.strftime("reasoning-%Y%m%d-%H%M%S")
    folder.mkdir(parents=True)
    print(folder, flush=True)
    for name in ("q05", "q36", "muse"):
        run(name, folder)
    report(folder)

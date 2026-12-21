#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
name=cloudbill-llm-lab
image=ghcr.io/ggml-org/llama.cpp@sha256:2819eb6e66a3748779389ee00ad9fa3b70671db6f066fa259931b732b5e72c10
model=data/models/qwen05.gguf
runtime() { colima nerdctl -p cloudbill -- "$@"; }
case "${1:-check}" in
  start)
    if ! runtime inspect "$name" >/dev/null 2>&1; then
      mkdir -p data/models
      if [[ ! -f "$model" ]]; then cp ../work/local/model.gguf "$model"; fi
      echo "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db  $model" | shasum -a 256 -c -
      runtime run -d --name "$name" -p 127.0.0.1:18082:8080 -v "$PWD/$model:/model.gguf:ro" "$image" -m /model.gguf --host 0.0.0.0 --port 8080 -c 2048
    elif [[ "$(runtime inspect --format '{{.State.Running}}' "$name")" != true ]]; then
      runtime start "$name"
    fi
    ;;
  stop) runtime stop "$name"; exit ;;
  check) ;;
  *) echo "usage: $0 [start|check|stop]"; exit 2 ;;
esac
for i in {1..30}; do
  if curl -fs --max-time 2 http://127.0.0.1:18082/health; then
    echo
    exec ./gradlew -q localDemo --args=--container
  fi
  sleep 1
done
echo "18082 응답 없음. 컨테이너 로그를 확인하세요." >&2
exit 1

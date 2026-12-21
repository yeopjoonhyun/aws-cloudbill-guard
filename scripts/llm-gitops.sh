#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
repo=data/llm-git
argo() { kubectl --context colima-cloudbill -n argocd "$@"; }
lab() { kubectl --context colima-cloudbill -n cloudbill-lab "$@"; }
configgit() { git -C "$repo" -c user.name=Lab -c user.email=lab@localhost "$@"; }
case ${1:-status} in
 status)
    argo get apps
    configgit log -3 --oneline
    lab get pods -l serving.kserve.io/inferenceservice=cloudbill-llm
    exit ;;
 init)
    mkdir -p "$repo"
    git init -q -b main "$repo"
    sed "s|__REPO__|$PWD/$repo/.git|" llmops/gitops/server.yaml.in | lab apply -f -
    lab rollout status deploy/llm-git --timeout=90s
    argo apply -f llmops/gitops/app.yaml
    ;;
 upgrade|rollback|metrics) ;;
 *) exit 2 ;;
esac
test -d "$repo/.git"
test -z "$(configgit status --porcelain)"
id=05
hash=74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db
if [[ $1 == metrics ]] && ! grep -q qwen05.gguf "$repo/model.yaml"; then echo "0.5B 배포에서 실행하세요"; exit 1; fi
if [[ $1 == upgrade ]]; then
    id=15
    hash=6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e
    if [[ ! -f data/models/qwen15.gguf ]]; then cp ../work/local/model15.gguf data/models/qwen15.gguf; fi
fi
model="$PWD/data/models/qwen$id.gguf"
echo "$hash  $model" | shasum -a 256 -c -
sed -e "s|__MODEL_FILE__|$model|" -e 's/Replicas: 1/Replicas: 2/g' llmops/qwen.yaml.in > "$repo/model.yaml"
configgit add model.yaml
configgit diff --cached --quiet || configgit commit -m "$1 Qwen qwen$id.gguf"
rev=$(configgit rev-parse HEAD)
argo annotate app cloudbill-llm argocd.argoproj.io/refresh=hard --overwrite
argo patch app cloudbill-llm --type merge -p "{\"operation\":{\"sync\":{\"revision\":\"$rev\"}}}"
for i in {1..90}; do
    state=$(argo get app cloudbill-llm -o jsonpath='{.status.operationState.syncResult.revision} {.status.operationState.phase} {.status.sync.status}')
    path_now=$(lab get deploy cloudbill-llm-predictor -o jsonpath='{.spec.template.spec.volumes[?(@.name=="weights")].hostPath.path}')
    if [[ "$state" == "$rev Succeeded Synced" && "$path_now" == "$model" ]]; then
        echo "$state $path_now"
        lab rollout status deploy/cloudbill-llm-predictor --timeout=150s
        ./scripts/kserve-llm.sh check
        exit 0
    fi
    sleep 1
done
echo "$state $path_now" >&2
exit 1

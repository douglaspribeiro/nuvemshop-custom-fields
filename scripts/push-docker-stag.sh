#!/usr/bin/env bash
# Publica uma candidata ARM64 para o NS-Homolog, sem gerar release.
set -euo pipefail

image=ghcr.io/douglaspribeiro/nuvemshop-custom-fields-staging

notify_infrastructure() {
    local digest=$1 token payload
    token=${INFRA_DISPATCH_TOKEN:-${GH_TOKEN:-}}
    if [[ -z "$token" ]] && command -v gh >/dev/null; then
        token=$(gh auth token --hostname github.com 2>/dev/null) || token=''
    fi
    if [[ -z "$token" ]]; then
        token=$(jq -er '.auths["ghcr.io"].auth | @base64d | split(":")[1]' \
            "${DOCKER_CONFIG:-$HOME/.docker}/config.json" 2>/dev/null) || token=''
    fi
    if [[ ! "$token" =~ ^[a-zA-Z0-9_]+$ ]]; then
        echo 'Configure INFRA_DISPATCH_TOKEN com acesso de escrita a Actions no server-docker-1.' >&2
        return 1
    fi
    payload=$(jq -cn --arg digest "$digest" '{ref:"main",inputs:{apply:true,digest:$digest}}')
    if ! printf 'header = "Authorization: Bearer %s"\n' "$token" |
        curl --disable --config - --fail --silent --show-error --max-time 20 --retry 2 --output /dev/null \
            --header 'Accept: application/vnd.github+json' --header 'Content-Type: application/json' \
            --data "$payload" \
            https://api.github.com/repos/douglaspribeiro/server-docker-1/actions/workflows/promote-nuvemshop-custom-fields-staging.yml/dispatches
    then
        printf 'Digest publicado: %s. Para reenviar, execute %s --promote-digest %s.\n' "$digest" "$0" "$digest" >&2
        return 1
    fi
    echo 'Promoção solicitada: https://github.com/douglaspribeiro/server-docker-1/actions/workflows/promote-nuvemshop-custom-fields-staging.yml'
}

if [[ ${1:-} == --promote-digest ]]; then
    if [[ $# != 2 || ! "$2" =~ ^sha256:[a-f0-9]{64}$ ]]; then
        echo 'Uso: scripts/push-docker-stag.sh --promote-digest sha256:<digest>' >&2
        exit 1
    fi
    docker buildx imagetools inspect "$image@$2" >/dev/null
    notify_infrastructure "$2"
    exit
fi


bundles_only=false
if [[ ${1:-} == --bundles-only ]]; then
    bundles_only=true
    shift
fi
if [[ ${1:-} == --help || $# -gt 1 ]]; then
    echo 'Uso: scripts/push-docker-stag.sh [--bundles-only] [commit]'
    echo 'Para reenviar uma candidata já publicada: scripts/push-docker-stag.sh --promote-digest sha256:<digest>'
    echo 'Os bundles do Partner ficam em src/main/frontend/dist-stag/sha-<commit> por padrão.'
    echo 'Use NC_STAG_BUNDLE_DIR para escolher outro diretório.'
    [[ $# -le 1 ]]
    exit
fi

cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
commit=$(git rev-parse --verify --end-of-options "${1:-HEAD}^{commit}")
tag="sha-${commit}"
bundle_dir=${NC_STAG_BUNDLE_DIR:-src/main/frontend/dist-stag}
mkdir -p -- "$bundle_dir"
bundle_dir=$(cd -- "$bundle_dir" && pwd)
build_dir=$(mktemp -d)
trap 'rm -rf -- "$build_dir"' EXIT

# O contexto vem do commit, inclusive quando o checkout tem edições locais.
git archive "$commit" | tar -x -C "$build_dir"
cd -- "$build_dir"

if ! mvn -version | grep -F 'Java version: 25' >/dev/null; then
    echo 'O build exige Maven com Java 25.' >&2
    exit 1
fi

export SOURCE_DATE_EPOCH=1577836800
maven_goals=(clean package)
if "$bundles_only"; then
    maven_goals=(generate-resources -Dskip.frontend.tests=true)
fi
mvn -B -ntp "${maven_goals[@]}" -Dskip.frontend=false -Dapp.base.url=https://nc-stag.wzhub.pro

dist=src/main/frontend/dist
mkdir -p -- "$bundle_dir/$tag"
cp "$dist"/{nuvemshop-storefront-sdk,nuvemshop-checkout-sdk,partner-legado-js,partner-legadov2}.js \
    "$dist"/complementos-produto-{sdk,legado}.js \
    "$dist"/avise-me-{sdk,legado,nc-sdk,nc-legado}.js \
    "$bundle_dir/$tag/"
printf 'Bundles do Partner: %s\n' "$bundle_dir/$tag"

if "$bundles_only"; then
    exit
fi

docker buildx build --builder "${NC_STAG_BUILDER:-multi-arch-builder}" \
    --platform linux/arm64 --pull \
    --build-arg "APP_VERSION=$tag" --build-arg "SOURCE_DATE_EPOCH=$SOURCE_DATE_EPOCH" \
    --label "org.opencontainers.image.revision=$commit" \
    --label "org.opencontainers.image.version=$tag" \
    --tag "$image:$tag" --push --metadata-file build-metadata.json .

digest=$(jq -er '."containerimage.digest" | select(test("^sha256:[a-f0-9]{64}$"))' build-metadata.json)
reference="$image@$digest"
printf 'Commit: %s\nImagem: %s\n' "$commit" "$reference"

notify_infrastructure "$digest"

#!/usr/bin/env bash
# Publica uma candidata ARM64 para o NS-Homolog, sem gerar release.
set -euo pipefail

if [[ ${1:-} == --help || $# -gt 1 ]]; then
    echo 'Uso: scripts/push-docker-stag.sh [commit]'
    echo 'Defina NC_STAG_BUNDLE_DIR para exportar os bundles usados no Partner Portal.'
    [[ $# -le 1 ]]
    exit
fi

cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
bundle_dir=${NC_STAG_BUNDLE_DIR:-}
if [[ -n "$bundle_dir" ]]; then
    mkdir -p -- "$bundle_dir"
    bundle_dir=$(cd -- "$bundle_dir" && pwd)
fi
commit=$(git rev-parse --verify --end-of-options "${1:-HEAD}^{commit}")
image=ghcr.io/douglaspribeiro/nuvemshop-custom-fields-staging
tag="sha-${commit}"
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
mvn -B -ntp clean package -Dapp.base.url=https://nc-stag.wzhub.pro

docker buildx build --builder "${NC_STAG_BUILDER:-multi-arch-builder}" \
    --platform linux/arm64 --pull \
    --build-arg "APP_VERSION=$tag" --build-arg "SOURCE_DATE_EPOCH=$SOURCE_DATE_EPOCH" \
    --label "org.opencontainers.image.revision=$commit" \
    --label "org.opencontainers.image.version=$tag" \
    --tag "$image:$tag" --tag "$image:latest" --push --metadata-file build-metadata.json .

digest=$(jq -er '."containerimage.digest" | select(test("^sha256:[a-f0-9]{64}$"))' build-metadata.json)
reference="$image@$digest"
printf 'Commit: %s\nImagem: %s\n' "$commit" "$reference"

if [[ -n "$bundle_dir" ]]; then
    mkdir -p -- "$bundle_dir/$tag"
    dist=src/main/frontend/dist
    cp "$dist"/{nuvemshop-storefront-sdk,nuvemshop-checkout-sdk,partner-legado-js,partner-legadov2}.js \
        "$dist"/complementos-produto-{sdk,legado}.js \
        "$dist"/avise-me-{sdk,legado,nc-sdk,nc-legado}.js \
        "$bundle_dir/$tag/"
    printf 'Bundles do Partner: %s\n' "$bundle_dir/$tag"
fi

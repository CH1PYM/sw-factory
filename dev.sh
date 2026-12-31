#!/usr/bin/env bash
# Ovládání celého systému, přehled příkazů je dole v nápovědě.
set -euo pipefail
cd "$(dirname "$0")"
services=(customer-service order-service usage-service network-simulator)

gradle_all() {
  local pids=() failed=0
  for s in "${services[@]}"; do (cd "$s" && ./gradlew "$@" --console=plain) & pids+=($!); done
  for p in "${pids[@]}"; do wait "$p" || failed=1; done
  return $failed
}

# Spustí krok potichu, výpis ukáže jen při chybě.
quiet() {
  local name=$1 log; shift
  log=$(mktemp)
  if "$@" >"$log" 2>&1; then echo "ok     $name"; rm "$log"; return 0; fi
  echo "CHYBA  $name"; grep -vE '^\s+at ' "$log" | tail -60; rm "$log"; return 1
}

service_tests() { (cd "$1" && ./gradlew test --console=plain); }

breaking() {
  local old; old=$(mktemp)
  git show "$1:gateway/supergraph.graphql" >"$old" && node gateway/compose-supergraph.mjs --breaking "$old"
  local result=$?; rm "$old"; return $result
}

# Stejné kontroly jako v CI. Projde všechny, i když některá selže.
check() {
  local base=$1 pids=() failed=0
  [ -d gateway/node_modules ] || npm --prefix gateway ci
  quiet "pravidla projektu" node tools/check-rules.mjs --base "$base" || failed=1
  quiet "schémata jdou složit" npm --prefix gateway run check || failed=1
  quiet "API zůstalo kompatibilní" breaking "$base" || failed=1
  quiet "manifesty" docker run --rm -v "$PWD/k8s:/k8s:ro" ghcr.io/yannh/kubeconform:v0.7.0 -strict -summary /k8s || failed=1
  for s in "${services[@]}"; do quiet "testy $s" service_tests "$s" & pids+=($!); done
  for p in "${pids[@]}"; do wait "$p" || failed=1; done
  return $failed
}

case "${1:-}" in
  build) gradle_all bootJar ;;
  up)
    [ -d gateway/node_modules ] || npm --prefix gateway ci
    npm --prefix gateway run compose
    gradle_all bootJar
    docker compose -f infra/compose.yaml up -d --build
    ;;
  down) docker compose -f infra/compose.yaml down -v ;; # -v smaže i data
  test) gradle_all test ;;
  rules) node tools/check-rules.mjs --base "${2:-main}" ;;
  check) check "${2:-main}" ;;
  smoke) node tools/smoke.mjs ;;
  token)
    curl -sf http://localhost:8180/realms/selfcare/protocol/openid-connect/token \
      -d grant_type=password -d client_id=selfcare-app -d "username=${2:?jméno}" -d "password=${2}" |
      sed -E 's/.*"access_token":"([^"]+)".*/\1/'
    ;;
  *)
    cat >&2 <<HELP
Použití: $0 <příkaz>
  up             sestaví a spustí celý systém
  down           vypne ho a smaže data
  token <jméno>  vypíše přihlašovací token (jana, petr)
  smoke          projde běžící systém přes gateway
  rules [větev]  pravidla projektu, asi vteřina
  check [větev]  všechny kontroly jako v CI, porovnává s větví (main)
  test           jen testy služeb
  build          jen sestavení
HELP
    exit 1
    ;;
esac

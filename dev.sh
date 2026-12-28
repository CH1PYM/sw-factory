#!/usr/bin/env bash
# Ovládání celého systému: ./dev.sh build | up | down | test | token <jméno>
set -euo pipefail
cd "$(dirname "$0")"
services=(customer-service order-service usage-service network-simulator)

gradle_all() {
  local pids=() failed=0
  for s in "${services[@]}"; do (cd "$s" && ./gradlew "$@" --console=plain) & pids+=($!); done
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
  token)
    curl -sf http://localhost:8180/realms/selfcare/protocol/openid-connect/token \
      -d grant_type=password -d client_id=selfcare-app -d "username=${2:?jméno}" -d "password=${2}" |
      sed -E 's/.*"access_token":"([^"]+)".*/\1/'
    ;;
  *) echo "Použití: $0 build | up | down | test | token <jméno>" >&2; exit 1 ;;
esac

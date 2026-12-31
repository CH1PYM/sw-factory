#!/usr/bin/env bash
# Ovládání celého systému, přehled příkazů je dole v nápovědě.
set -euo pipefail
cd "$(dirname "$0")"
services=(customer-service order-service usage-service network-simulator)

# Každý git worktree dostane vlastní číslo, a tím i jméno kontejnerů, porty a data. Hlavní složka číslo nemá.
# Přiděluje se hned při prvním příkazu, aby "down" z nové kopie nikdy nevypnul hlavní systém.
assign_copy() {
  local common used n
  common=$(git rev-parse --path-format=absolute --git-common-dir)
  [ "$(git rev-parse --path-format=absolute --git-dir)" = "$common" ] && return
  [ -f infra/.env ] && return
  exec 9>"$common/copies.lock"; flock 9
  used=$({ git worktree list --porcelain | sed -n 's/^worktree //p' | while read -r w; do sed -n 's/^COPY=//p' "$w/infra/.env" 2>/dev/null || true; done
           docker compose ls -a -q | sed -n 's/^selfcare-//p'; })
  for n in 1 2 3 4 5 6 7 8 9; do
    grep -qx "$n" <<<"$used" && continue
    {
      echo "COPY=$n"
      for p in GATEWAY:4000 GRAFANA:3000 KEYCLOAK:8180 CUSTOMER:8084 ORDER:8082 USAGE:8083 SIMULATOR:8090 POSTGRES:5433 KAFKA:29092; do
        echo "${p%:*}_PORT=$((${p#*:} + n * 100))"
      done
    } >infra/.env
    exec 9>&-
    return
  done
  echo "Všech 9 kopií je obsazených. Některou vypni přes ./dev.sh down a odstraň přes git worktree remove." >&2
  exit 1
}

assign_copy
if [ -f infra/.env ]; then set -a; . infra/.env; set +a; fi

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

ktlint() { order-service/gradlew -q -p tools/ktlint "$1" --console=plain; }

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
  quiet "styl kódu (oprava: ./dev.sh format)" ktlint check || failed=1
  quiet "schémata jdou složit" npm --prefix gateway run check || failed=1
  quiet "API zůstalo kompatibilní" breaking "$base" || failed=1
  quiet "manifesty" docker run --rm -v "$PWD/k8s:/k8s:ro" ghcr.io/yannh/kubeconform:v0.7.0 -strict -summary /k8s || failed=1
  for s in "${services[@]}"; do quiet "testy $s" service_tests "$s" & pids+=($!); done
  for p in "${pids[@]}"; do wait "$p" || failed=1; done
  return $failed
}

# Připraví změnu pro kontrolora, který sám nemůže nic spouštět.
review() {
  if [ -n "$(git status --porcelain)" ]; then
    echo "Nejdřív ulož změny do Gitu, jinak by je kontrolor neviděl:" >&2
    git status --short >&2
    return 1
  fi
  mkdir -p .review
  git diff "$1...HEAD" >.review/change.diff
  [ -s .review/change.diff ] || { echo "Proti $1 tu není žádná změna." >&2; return 1; }
  git diff --stat "$1...HEAD"
}

case "${1:-}" in
  build) gradle_all bootJar ;;
  up)
    [ -d gateway/node_modules ] || npm --prefix gateway ci
    npm --prefix gateway run compose
    gradle_all bootJar
    docker compose -f infra/compose.yaml up -d --build
    echo "API http://localhost:${GATEWAY_PORT:-4000}  Grafana http://localhost:${GRAFANA_PORT:-3000}  Keycloak http://localhost:${KEYCLOAK_PORT:-8180}"
    ;;
  down) docker compose -f infra/compose.yaml down -v ;; # -v smaže i data
  test) gradle_all test ;;
  rules) node tools/check-rules.mjs --base "${2:-main}" ;;
  check) check "${2:-main}" ;;
  lint) ktlint check ;;
  format) ktlint format ;;
  review) review "${2:-main}" ;;
  smoke) node tools/smoke.mjs ;;
  token)
    curl -sf "http://localhost:${KEYCLOAK_PORT:-8180}/realms/selfcare/protocol/openid-connect/token" \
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
  review [větev] připraví rozdíl pro agenta kontrolora
  lint           styl Kotlinu
  format         opraví styl, co jde opravit samo
  test           jen testy služeb
  build          jen sestavení
HELP
    exit 1
    ;;
esac

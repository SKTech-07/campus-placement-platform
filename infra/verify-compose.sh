#!/usr/bin/env bash
# Run on a clean checkout with port 3306 free. The generated Compose project owns its volume.
set -euo pipefail
cd "$(dirname "$0")/.."
project="placementcheck$(openssl rand -hex 16)"
work=$(mktemp -d "${TMPDIR:-/tmp}/${project}.XXXXXXXX")
pid=
compose_started=false
cleanup() {
    local status=$?
    trap - EXIT
    trap '' HUP INT TERM
    if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
    if [[ "$compose_started" == true ]]; then
        "${compose[@]}" down --volumes || status=1
    fi
    rm -f -- "$work/backend.log" || status=1
    rmdir -- "$work" || status=1
    exit "$status"
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
export MYSQL_PASSWORD="$(openssl rand -hex 24)"
export MYSQL_ROOT_PASSWORD="$(openssl rand -hex 24)"
compose=(docker compose)
if ! docker compose version >/dev/null 2>&1; then compose=(docker-compose); fi
compose+=(-f compose.yaml -p "$project" --env-file /dev/null)
# Refuse to adopt any pre-existing resources, including a stopped run's volume.
for resource in container network volume; do
    options=(ls -q)
    if [[ "$resource" == container ]]; then options+=(-a); fi
    existing=$(docker "$resource" "${options[@]}" --filter "label=com.docker.compose.project=$project")
    [[ -z "$existing" ]] || { echo "Compose project already exists: $project" >&2; exit 1; }
done
volumes=$(docker volume ls --format '{{.Name}}')
networks=$(docker network ls --format '{{.Name}}')
if grep -Fxq "${project}_mysql-data" <<< "$volumes" || grep -Fxq "${project}_default" <<< "$networks"; then
    echo "Compose resource name already in use: $project" >&2
    exit 1
fi
compose_started=true
"${compose[@]}" up -d --wait mysql
(cd backend && ./mvnw -B -DskipTests package)
java -jar backend/target/placement-0.1.0-SNAPSHOT.jar --spring.datasource.url="jdbc:mysql://127.0.0.1:3306/placement?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true" --spring.datasource.username=placement --server.port=0 --server.address=127.0.0.1 >"$work/backend.log" 2>&1 &
pid=$!
for attempt in {1..60}; do
    port=$(sed -nE 's/.*Tomcat started on port ([0-9]+).*/\1/p' "$work/backend.log" | tail -1)
    if [[ -n "$port" ]] && curl -fsS "http://127.0.0.1:$port/actuator/health" | grep -q '"status":"UP"'; then break; fi
    if ! kill -0 "$pid" 2>/dev/null || [[ "$attempt" == 60 ]]; then cat "$work/backend.log"; exit 1; fi
    sleep 1
done
query() {
    "${compose[@]}" exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -u "$MYSQL_USER" -N -B "$MYSQL_DATABASE" -e "$1"' sh "$1"
}
[[ "$(query "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name <> 'flyway_schema_history'")" == 13 ]]
[[ "$(query 'SELECT COUNT(*) FROM departments WHERE active=1')" == 9 ]]
[[ "$(query 'SELECT GROUP_CONCAT(version ORDER BY installed_rank) FROM flyway_schema_history WHERE success=1')" == 1,2,3,4,5,6 ]]
echo "Backend healthy. Verified 13 application tables, 9 active departments and Flyway V1–V6."

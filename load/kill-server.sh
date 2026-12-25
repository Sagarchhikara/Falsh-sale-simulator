#!/usr/bin/env bash
# Runs a big sale on three servers, kills one in the middle, and checks that no order is lost and no unit sold twice.
#   load/kill-server.sh QUEUE
# Needs Docker and SPRING_PROFILES_ACTIVE=loadtest in .env. Afterwards, `docker compose up -d --remove-orphans` goes
# back to one server.
set -euo pipefail
strategy=${1:?Usage: load/kill-server.sh ROW_LOCK|ATOMIC|REDIS|QUEUE}
cd "$(dirname "$0")/.."
api=${API_URL:-http://localhost:8080}
db_user=$(set -a; . ./.env; echo "${DB_USER:-flashsale}")
compose() { docker compose -f docker-compose.yml -f load/three-servers.yml "$@"; }
sql() { compose exec -T db psql -qtAU "$db_user" flashsale -c "$1"; }

compose up -d --build --force-recreate backend balancer
for server in $(compose ps -q backend); do
  # Not a pipe: grep stops at the first match, and pipefail would count that as a failure of docker logs.
  until grep -q 'Started FlashSaleApplication' <(docker logs "$server" 2>&1); do sleep 1; done
done
until curl -sf -o /dev/null "$api/actuator/health"; do sleep 1; done

before=$(sql "SELECT count(*) FROM test_runs")
load/run.sh big-rush "$strategy" &
run=$!
sold=0
until [ "$sold" -ge 2000 ]; do
  kill -0 $run 2> /dev/null || { echo "The run ended before a server could be killed" >&2; exit 1; }
  sleep 0.1
  sold=$(sql "SELECT total_stock - available_stock FROM sales WHERE (SELECT count(*) FROM test_runs) > $before
              AND id = (SELECT sale_id FROM test_runs ORDER BY started_at DESC LIMIT 1)")
  sold=${sold:-0}
done
docker kill "$(compose ps -q backend | head -1)" > /dev/null
echo "Killed one of the three servers after about $sold sales"
wait $run

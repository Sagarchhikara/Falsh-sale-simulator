#!/usr/bin/env bash
# Runs one load test and checks the result.
#   load/run.sh rush ATOMIC
# Needs the backend with SPRING_PROFILES_ACTIVE=loadtest, python3, and either k6 or Docker.
set -euo pipefail

usage="Usage: load/run.sh rush|big-rush|retry|expiry|late-payment NAIVE|ROW_LOCK|ATOMIC|REDIS|QUEUE"
scenario=${1:?$usage}
strategy=${2:?$usage}
stock=100 script=$scenario
case $scenario in
  rush)         buyers=10000 hold=300 wait=0 ;;
  big-rush)     buyers=10000 hold=300 wait=0 stock=10000 script=rush ;;
  retry)        buyers=2000  hold=300 wait=0 ;;
  expiry)       buyers=10000 hold=5   wait=10 ;;
  late-payment) buyers=100   hold=5   wait=25 ;;
  *) echo "$usage" >&2; exit 2 ;;
esac

root=$(cd "$(dirname "$0")/.." && pwd)
set -a; . "$root/.env"; set +a
export API_URL=${API_URL:-http://localhost:8080}

# Holds login tokens, so it is deleted at the end
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

api() { # method path body-file
  curl -sS --fail-with-body -X "$1" "$API_URL$2" -H 'Content-Type: application/json' \
    ${token:+-H "Authorization: Bearer $token"} --data-binary "@$3"
}
field() { python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))[sys.argv[2]])' "$1" "$2"; }

python3 -c 'import json,os; print(json.dumps({"email": os.environ["ADMIN_EMAIL"], "password": os.environ["ADMIN_PASSWORD"]}))' > "$work/login"
api POST /api/auth/login "$work/login" > "$work/session"
token=$(field "$work/session" token)

echo "{\"scenario\":\"$scenario\",\"strategy\":\"$strategy\",\"buyers\":$buyers,\"stock\":$stock,\"holdSeconds\":$hold}" > "$work/start"
api POST /api/admin/test-runs "$work/start" > "$work/run"
run_id=$(field "$work/run" id)
export SALE_ID=$(field "$work/run" saleId) BUYERS=$buyers
# Tells a caller such as load/kill-server.sh which sale this run uses
if [ -n "${SALE_ID_FILE:-}" ]; then echo "$SALE_ID" > "$SALE_ID_FILE"; fi
python3 -c 'import json,sys; json.dump(json.load(open(sys.argv[1]))["tokens"], open(sys.argv[2], "w"))' "$work/run" "$work/tokens.json"

echo "Running $scenario with $strategy..."
if command -v k6 > /dev/null; then
  TOKENS_FILE=$work/tokens.json SUMMARY_FILE=$work/summary.json k6 run --quiet "$root/load/scenarios/$script.js"
else
  docker run --rm --network host --user "$(id -u):$(id -g)" --security-opt label=disable \
    -v "$root/load/scenarios:/scenarios:ro" -v "$work:/work" \
    -e API_URL -e SALE_ID -e BUYERS -e TOKENS_FILE=/work/tokens.json -e SUMMARY_FILE=/work/summary.json \
    grafana/k6:latest run --quiet "/scenarios/$script.js"
fi

# Lets the last holds expire and the last payments arrive
sleep "$wait"

python3 - "$work/summary.json" <<'PY'
import json, os, sys
summary = json.load(open(sys.argv[1]))
cpu = next((l.split(":", 1)[1].strip() for l in open("/proc/cpuinfo") if l.startswith("model name")), "unknown")
summary["machine"] = {
    "cpu": cpu, "cores": os.cpu_count(),
    "memoryGb": round(os.sysconf("SC_PAGE_SIZE") * os.sysconf("SC_PHYS_PAGES") / 2**30),
    "dbPoolSize": int(os.environ.get("DB_POOL_SIZE") or 10),
}
json.dump(summary, open(sys.argv[1], "w"))
PY
result="$root/load/results/$(date +%Y%m%d-%H%M%S)-$scenario-$strategy-pool${DB_POOL_SIZE:-10}.json"
api POST "/api/admin/test-runs/$run_id/finish" "$work/summary.json" > "$work/finished"

python3 - "$work/finished" "$result" "$scenario" "$strategy" "$stock" <<'PY'
import json, sys
run = json.load(open(sys.argv[1]))
scenario, strategy, configured = sys.argv[3], sys.argv[4], int(sys.argv[5])
s, stock, payments = run["summary"], run["summary"]["stock"], run["summary"]["payments"]
json.dump({k: run[k] for k in ("id", "strategy", "config", "summary", "oversoldBy", "startedAt")}, open(sys.argv[2], "w"), indent=2)
ms = lambda l: "p50 {p50:.1f}  p95 {p95:.1f}  p99 {p99:.1f} ms  ({count})".format(**l) if l else "none"
print(f"""Oversold by   {run['oversoldBy']}
Requests/s    {s['requestsPerSecond']:.0f}
All requests  {ms(s['latency'])}
Sales         {ms(s['reservedLatency'])}
Sold out      {ms(s['soldOutLatency'])}
Stock         {stock}
Payments      {payments}
Sent again    {s['resent']} (no answer came the first time)""")
if strategy == "NAIVE":
    sys.exit(0)  # broken on purpose, so there is nothing to check
active = stock["held"] + stock["paid"]
checks = {"nothing oversold": run["oversoldBy"] == 0, "stock difference is 0": stock["difference"] == 0,
          "no unexpected answers": s["wrongAnswers"] == 0}
if scenario in ("rush", "big-rush", "retry"):
    # Compared with the stock this script asked for, not with what the server reports
    checks[f"exactly {configured} orders"] = active == configured and stock["total"] == configured
if scenario == "expiry":
    checks["no hold left over"] = stock["held"] == 0
    checks["some holds expired"] = stock["expired"] > 0
if scenario == "late-payment":
    checks["every late payment refunded"] = set(payments) == {"REFUNDED"}
    checks["no expired order was paid"] = stock["paid"] == 0
for name, ok in checks.items():
    print("PASS" if ok else "FAIL", name)
sys.exit(0 if all(checks.values()) else 1)
PY

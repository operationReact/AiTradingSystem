#!/usr/bin/env bash
# Run on the existing owner-private PAPER host, only after an operator has loaded
# the reviewed image from the approved release path. Never build or pull here.
set -euo pipefail
umask 077
[[ $# == 1 && "$1" =~ ^sha256:[0-9a-f]{64}$ ]] || { echo "Exact local image ID required"; exit 2; }
image="$1"
[[ "$(docker image inspect "$image" --format '{{.Id}}')" == "$image" ]]
[[ "$(docker image inspect "$image" --format '{{.Config.User}}')" == "65532:65532" ]]
# Preserve scarce headroom for existing PostgreSQL and the replay worker.
available=$(awk '/MemAvailable:/ {print $2}' /proc/meminfo)
[[ "$available" -ge 1228800 ]] || { echo "Insufficient available memory for pilot"; exit 3; }
root=/var/lib/minttick/research-artifacts
install -d -m 700 "$root"
exec 9>"$root/.opportunity-training.lock"
flock -n 9 || { echo "Another pilot is running"; exit 3; }
owner=$(docker exec aitradingsystem-paper-backend-1 printenv MINTTICK_ANGEL_ONE_OWNER_SUB)
[[ -n "$owner" && ${#owner} -le 200 ]] || { echo "Owner not configured"; exit 2; }
dir=$(mktemp -d "$root/opportunity-v1-XXXXXX")
container="minttick-opportunity-${dir##*-}"
cleanup() {
  docker rm -f "$container" >/dev/null 2>&1 || true
  rm -f "$dir/bundle.json"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
sql="$(dirname "$0")/export_opportunity_pilot.sql"
{
  echo 'BEGIN READ ONLY ISOLATION LEVEL REPEATABLE READ;'
  echo "SET LOCAL statement_timeout='30s';"
  cat "$sql"
  echo 'COMMIT;'
} | docker exec -i aitradingsystem-paper-postgres-1 sh -c \
  'psql -X -Atq -v ON_ERROR_STOP=1 -v owner="$1" -U "$POSTGRES_USER" -d "$POSTGRES_DB"' sh "$owner" \
  > "$dir/bundle.json"
unset owner
[[ -s "$dir/bundle.json" ]] || { echo "Validated cohort not available"; exit 4; }
# The root-only parent prevents other local users from traversing these files.
chown 65532:65532 "$dir/bundle.json"
chmod 400 "$dir/bundle.json"
install -d -m 700 -o 65532 -g 65532 "$dir/output"
timeout --kill-after=15s 20m docker run --rm --name "$container" --pull never --network none --read-only \
  --cpus 1 --memory 768m --memory-swap 768m --pids-limit 96 \
  --cap-drop ALL --security-opt no-new-privileges --user 65532:65532 \
  --tmpfs /tmp:rw,noexec,nosuid,size=64m \
  --mount "type=bind,src=$dir/bundle.json,dst=/input/bundle.json,readonly" \
  --mount "type=bind,src=$dir/output,dst=/output" \
  "$image" /input/bundle.json /output/model
# Never persist source candles once the offline model fit is finished.
test -s "$dir/output/model/pilot-receipt.json"
echo "Private model artifacts committed locally."

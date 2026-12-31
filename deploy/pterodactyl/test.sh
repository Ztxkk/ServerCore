#!/usr/bin/env bash
# Runs the image with the restrictions of Pterodactyl: read-only system, a user without a name, few rights, commands on the console.
set -euo pipefail
image=${1:-servercore-pterodactyl:local}
folder=$(mktemp -d); console=$folder/console; log=$folder/log; mkdir "$folder/data"; chmod 777 "$folder/data"; mkfifo "$console"
cleanup() { docker rm -f sc-test > /dev/null 2>&1 || true; }
trap 'cat "$log"; cleanup' EXIT

start() {
  : > "$log"
  docker run --rm -i --name sc-test --user 999:981 --read-only --tmpfs /tmp:rw,exec,nosuid,size=100M --memory 1536m --pids-limit 512 \
    --cap-drop ALL --security-opt no-new-privileges -e SERVER_PORT=18080 -e REDIS_PORT=16379 -e DATABASE_PORT=13306 \
    -e HOSTED_NETWORKS=5 -e "OPERATOR=Test Operator, Test Street 1" -e CONTACT=operator@example.com -p 127.0.0.1:18080:18080 -v "$folder/data:/home/container" "$image" < "$console" > "$log" 2>&1 &
  runner=$!
  exec 3> "$console"
  expect "The dashboard is available"
}
expect() { for _ in $(seq 90); do grep -q "$1" "$log" && return; kill -0 "$runner" || break; sleep 1; done; echo "missing: $1" >&2; return 1; }
login() {
  curl -fsS --retry 20 --retry-delay 1 --retry-all-errors -H 'Content-Type: application/json' \
    -d "{\"username\":\"ci\",\"password\":\"$1\"}" http://127.0.0.1:18080/api/v1/login | grep -q '"role":"OPERATOR"'
}
stop() { echo stop >&3; exec 3>&-; wait "$runner"; grep -q "Stopped" "$log"; }

start
expect "Wrote backups/"
echo "user ci operator" >&3
expect "Password of the user 'ci'"
password=$(sed -n "s/.*Password of the user 'ci': //p" "$log" | tr -d '\r')
login "$password"
curl -fsS http://127.0.0.1:18080/api/v1/registration | grep -q '"open":true'
curl -fsS http://127.0.0.1:18080/privacy | grep -q "Test Operator, Test Street 1"
echo "user ci root" >&3
expect "knows the roles"
stop
echo "first run ok"

# Everything is still there after a restart, and a backup can be restored.
docker run --rm --user 0 --entrypoint bash -v "$folder/data:/home/container" "$image" -c \
  'cp -p "$(ls -t backups/servercore-*.sql.gz | head -1)" restore.sql.gz && ls -la . secrets'
start
expect "Restoring restore.sql.gz"
login "$password"
stop
trap - EXIT
cleanup
echo "all checks passed"

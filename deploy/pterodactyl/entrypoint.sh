#!/usr/bin/env bash
# Runs Redis, MariaDB and the administration service as one server of Pterodactyl. Everything it stores is in /home/container.
# Console commands: user <name> <viewer|operator>, backup, stop
set -uo pipefail
umask 077
cd /home/container || exit 1
redis_port=${REDIS_PORT:-6379}
database_port=${DATABASE_PORT:-3306}
say() { echo "[ServerCore] $*"; }
random() { od -An -N"$1" -tx1 /dev/urandom | tr -d ' \n'; }

mkdir -p secrets config redis backups logs
for name in redis_password database_password database_root_password network_secret; do
  [ -s "secrets/$name" ] || random 32 > "secrets/$name"
done
printf '[client]\nuser=servercore\npassword=%s\nhost=127.0.0.1\nport=%s\n' "$(<secrets/database_password)" "$database_port" > secrets/client.cnf
printf '%s\n' \
  "ALTER USER 'root'@'localhost' IDENTIFIED BY '$(<secrets/database_root_password)';" \
  "CREATE DATABASE IF NOT EXISTS servercore CHARACTER SET utf8mb4;" \
  "CREATE USER IF NOT EXISTS 'servercore'@'%';" \
  "ALTER USER 'servercore'@'%' IDENTIFIED BY '$(<secrets/database_password)';" \
  "GRANT ALL PRIVILEGES ON servercore.* TO 'servercore'@'%';" > secrets/init.sql
# The same rights as in deploy/setup.sh.
printf '%s\n' "user default off" \
  "user servercore on #$(sha256sum < secrets/redis_password | cut -d' ' -f1) resetkeys resetchannels ~servercore:* &servercore:* -@all +@connection +@pubsub +@stream +@hash +@set +@string +@keyspace +eval +evalsha +time -@dangerous +info" \
  > secrets/users.acl

export SERVERCORE_SERVER_ID=${SERVER_ID:-admin} SERVERCORE_NETWORK_NAME=${NETWORK_NAME:-main} \
  SERVERCORE_REDIS_HOST=127.0.0.1 SERVERCORE_REDIS_PORT=$redis_port SERVERCORE_REDIS_USERNAME=servercore \
  SERVERCORE_REDIS_PASSWORD_FILE=$PWD/secrets/redis_password \
  SERVERCORE_STORAGE_HOST=127.0.0.1 SERVERCORE_STORAGE_PORT=$database_port \
  SERVERCORE_STORAGE_PASSWORD_FILE=$PWD/secrets/database_password \
  SERVERCORE_SECURITY_SECRET_FILE=$PWD/secrets/network_secret \
  SERVERCORE_ADMIN_LISTEN=0.0.0.0 SERVERCORE_ADMIN_PORT=${SERVER_PORT:-8080} SERVERCORE_ADMIN_BEHIND_PROXY=true

[ -z "${HOSTED_NETWORKS:-}" ] || export SERVERCORE_ADMIN_HOSTED_NETWORKS=$HOSTED_NETWORKS
[ -z "${OPERATOR:-}" ] || export SERVERCORE_ADMIN_OPERATOR=$OPERATOR
[ -z "${CONTACT:-}" ] || export SERVERCORE_ADMIN_CONTACT=$CONTACT

database_pid='' redis_pid='' admin_pid=''
running() { [ -n "$1" ] && kill -0 "$1" 2>/dev/null; }
end() { if running "$1"; then kill "$1"; wait "$1"; fi; }
start_admin() {
  java -XX:MaxRAMPercentage=30 -XX:+ExitOnOutOfMemoryError -jar /opt/servercore/admin.jar config < /dev/null &
  admin_pid=$!
}
shut_down() {
  trap '' INT TERM
  say "Stopping"
  end "$admin_pid"; end "$redis_pid"; end "$database_pid"
  say "Stopped"
  exit "$1"
}
trap 'shut_down 0' INT TERM

if [ ! -d database/mysql ]; then
  say "Creating the database"
  rm -rf database
  mariadb-install-db --no-defaults --datadir="$PWD/database" --auth-root-authentication-method=normal --skip-test-db \
    > logs/database-setup.log 2>&1 || { cat logs/database-setup.log; exit 1; }
fi
mariadbd --no-defaults --datadir="$PWD/database" --socket=/tmp/mariadb.sock --pid-file=/tmp/mariadb.pid --port="$database_port" \
  --bind-address=0.0.0.0 --character-set-server=utf8mb4 --innodb-buffer-pool-size=128M --init-file="$PWD/secrets/init.sql" \
  < /dev/null > logs/database.log 2>&1 &
database_pid=$!
redis-server --port "$redis_port" --bind 0.0.0.0 --protected-mode no --aclfile "$PWD/secrets/users.acl" --dir "$PWD/redis" \
  --appendonly yes --appendfsync everysec --save "" --maxmemory "${REDIS_MEMORY:-256mb}" --maxmemory-policy noeviction \
  < /dev/null > logs/redis.log 2>&1 &
redis_pid=$!

say "Waiting for the database"
for ((i = 0; i < 90; i++)); do
  running "$database_pid" && running "$redis_pid" || break
  mariadb --defaults-file=secrets/client.cnf -e 'SELECT 1' servercore > /dev/null 2>&1 && break
  sleep 1
done
if ! mariadb --defaults-file=secrets/client.cnf -e 'SELECT 1' servercore > /dev/null || ! running "$redis_pid"; then
  tail -n 20 logs/database.log logs/redis.log
  shut_down 1
fi

if [ -f restore.sql.gz ]; then
  say "Restoring restore.sql.gz"
  if gzip -dc restore.sql.gz | mariadb --defaults-file=secrets/client.cnf servercore; then
    mv restore.sql.gz "backups/restored-$(date +%Y%m%d-%H%M%S).sql.gz"
  else
    say "The restore failed. Fix or delete restore.sql.gz, then start again."
    shut_down 1
  fi
fi

backup() {
  local file
  file="backups/servercore-$(date +%Y%m%d-%H%M%S).sql.gz"
  if mariadb-dump --defaults-file=secrets/client.cnf --single-transaction --quick --no-tablespaces servercore | gzip > "$file.part"; then
    mv "$file.part" "$file"
    # Also the copies of an update or a restore, because they contain accounts of people.
    find backups \( -name 'servercore-*.sql.gz' -o -name 'before-update-*.sql.gz' -o -name 'restored-*.sql.gz' \) -mtime +14 -delete
    say "Wrote $file"
  else
    rm -f "$file.part"
    say "The backup failed"
  fi
}

add_user() {
  local password line others file=config/admin.properties
  password=$(random 12)
  # The password goes through a pipe, so that it never appears in the list of processes.
  line=$(printf '%s\n' "$password" | java -jar /opt/servercore/admin.jar user "$1" "$2" 2> /tmp/user.log) \
    || { tail -n 1 /tmp/user.log; return; }
  others=$(awk -v prefix="admin.users.$1=" 'index($0, prefix) != 1' "$file")
  printf '%s\n%s\n' "$others" "$line" > "$file"
  end "$admin_pid"
  start_admin
  say "Password of the user '$1': $password"
}

start_admin
while true; do
  if read -r -t 5 command name role rest; then
    case "$command" in
      stop) shut_down 0 ;;
      backup) backup ;;
      user) if [ -n "$role" ]; then add_user "$name" "$role"; else say "usage: user <name> <viewer|operator>"; fi ;;
      '') ;;
      *) say "Commands: user <name> <viewer|operator>, backup, stop" ;;
    esac
  elif [ $? -le 128 ]; then
    sleep 5 # The console was closed.
  fi
  for service in database redis admin; do
    pid=${service}_pid
    running "${!pid}" || { say "The $service has ended unexpectedly"; tail -n 20 "logs/$service.log" 2> /dev/null; shut_down 1; }
  done
  [ -n "$(find backups -name 'servercore-*.sql.gz' -mmin -1440 -print -quit)" ] || backup
done

#!/usr/bin/env bash
# Writes a compressed copy of the database to deploy/backups and deletes copies that are older than 14 days.
# Uses mariadb-dump of this machine if there is one, so that no rights for Docker are needed. Otherwise the one in the container.
set -euo pipefail
cd "$(dirname "$0")"
umask 077
mkdir -p backups
file="backups/servercore-$(date +%Y%m%d-%H%M%S).sql.gz"
trap 'rm -f "$file.part"' EXIT
dump() {
  if command -v mariadb-dump >/dev/null; then
    local address port
    address=$(sed -n 's/^BIND_ADDRESS=//p' .env); port=$(sed -n 's/^DATABASE_PORT=//p' .env)
    # A file descriptor instead of an argument, so that the password never appears in the list of processes.
    mariadb-dump --defaults-file=<(printf '[client]\nuser=servercore\npassword=%s\n' "$(cat secrets/database_password)") \
      -h "${address:-127.0.0.1}" -P "${port:-3306}" --single-transaction --quick --no-tablespaces servercore
  else
    docker compose exec -T mariadb sh -c \
      'MYSQL_PWD="$(cat /run/secrets/database_root_password)" exec mariadb-dump -uroot --single-transaction --quick servercore'
  fi
}
dump | gzip > "$file.part"
mv "$file.part" "$file"
find backups -name 'servercore-*.sql.gz' -mtime +14 -delete
echo "wrote $file"

#!/usr/bin/env bash
# Creates random passwords, the Redis users and .env for compose.yml. Never overwrites existing ones.
set -euo pipefail
cd "$(dirname "$0")"
command -v openssl >/dev/null || { echo "openssl is missing" >&2; exit 1; }

# Other users cannot enter the folder. The files inside are readable, because the containers run as different users.
mkdir -p secrets admin
chmod 700 secrets admin
for name in redis_password database_password database_root_password network_secret metrics_token; do
  if [ ! -s "secrets/$name" ]; then
    openssl rand -hex 32 | tr -d '\r\n' > "secrets/$name"
    echo "created secrets/$name"
  fi
  chmod 644 "secrets/$name"
done

# Only the hash of the password is stored here. The user may only touch the keys and channels of ServerCore.
hash=$(openssl dgst -sha256 < secrets/redis_password | awk '{print $NF}')
cat > secrets/users.acl <<ACL
user default off
user health on nopass resetkeys resetchannels -@all +ping
user servercore on #$hash resetkeys resetchannels ~servercore:* &servercore:* -@all +@connection +@pubsub +@stream +@hash +@set +@string +@keyspace +eval +evalsha +time -@dangerous +info
ACL
chmod 644 secrets/users.acl

if [ ! -f .env ]; then
  cat > .env <<ENV
# Domain of the dashboard. It has to point to this machine.
PANEL_DOMAIN=panel.example.com
NETWORK_NAME=main
# Address on which game servers reach Redis and MariaDB: loopback, or the address of a VPN. Never a public address.
BIND_ADDRESS=127.0.0.1
# Change these if other programs on this machine already use the ports.
REDIS_PORT=6379
DATABASE_PORT=3306
ADMIN_PORT=8080
REDIS_MEMORY=512mb
# "build" compiles the administration service here, "prebuilt" uses deploy/admin.jar
ADMIN_JAR_SOURCE=build
# Owner of the folder deploy/admin
ADMIN_UID=$(id -u)
ADMIN_GID=$(id -g)
ENV
  echo "created .env - set PANEL_DOMAIN there"
fi
echo "Done. The secrets are in $(pwd)/secrets. Keep a copy in a safe place."

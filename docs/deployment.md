# Deployment

This guide puts everything that a network shares on one Linux server (VPS): Redis, MariaDB, the administration service, and HTTPS for the
dashboard. Game servers and proxies run on the same machine, or on others that are connected through a VPN.

Every owner of a network runs an installation of their own, with their own Redis, database, secret and dashboard. Never connect servers of different
owners to the same installation: every member can read and change the player data of all others.

> Tested on 31 December 2026 on Ubuntu, next to other services: Redis, MariaDB and the administration service from
> `compose.yml` with the prebuilt jar, `setup.sh`, `add-user.sh`, `backup.sh` with a restore, and `nginx.sh` with a certificate from Let's Encrypt. Not tested yet:
> the build of the jar inside of Docker, the `https` profile with Caddy, and a restart of the machine.

## What you need

- A server with a current Linux, 2 GB of free memory for this part, and Docker with the Compose plugin
- A domain, for example `panel.example.com`, with an `A` (and `AAAA`) record for the server
- Open ports: 80 and 443 for the dashboard, 25565 for the proxy. Nothing else.

## 1. Prepare the server

Log in as a normal user with `sudo`, not as `root`, and allow only SSH keys. Example for a firewall with `ufw`:

```sh
sudo ufw default deny incoming
sudo ufw allow OpenSSH
sudo ufw allow 80,443/tcp
sudo ufw allow 443/udp
sudo ufw allow 25565/tcp
sudo ufw enable
```

Docker opens published ports past `ufw`. For this reason `compose.yml` binds Redis, MariaDB and the administration service to `127.0.0.1`. Do not change
that to `0.0.0.0`.

## 2. Create the secrets

```sh
git clone https://github.com/Ztxkk/ServerCore.git servercore && cd servercore
bash deploy/setup.sh
```

This creates random passwords in `deploy/secrets`, the Redis users, and `deploy/.env`. Set `PANEL_DOMAIN` in `deploy/.env`. Git ignores all of these files.
Running the script again changes nothing that exists.

If other programs already use the ports 6379, 3306 or 8080, change `REDIS_PORT`, `DATABASE_PORT` and `ADMIN_PORT` there. `ss -tln` lists the used ports.

Building the administration service needs about 3 GB of free memory. On a small or busy machine build it elsewhere with
`./gradlew :servercore-admin:shadowJar`, copy the jar to `deploy/admin.jar`, and set `ADMIN_JAR_SOURCE=prebuilt`. The server then needs only `.dockerignore`
and the folder `deploy`.

## 3. Start

```sh
cd deploy
docker compose build admin
docker compose --profile https up -d
docker compose ps
```

All services should become `healthy`. Caddy gets the certificate by itself on the first request.

If your user is not in the group `docker`, put `sudo` in front of the `docker` commands and scripts. Members of that group have the same power as `root`.

### If nginx already uses ports 80 and 443

This is the case next to Pterodactyl. Leave out `--profile https`, and let the script add a site to nginx. It needs `certbot` and `python3-certbot-nginx`:

```sh
docker compose up -d --wait
sudo bash nginx.sh panel.example.com
```

The script gets the certificate first and only then publishes the site. It changes no other site, and removes its own if nginx does not accept it. With another
web server, forward the domain to `http://127.0.0.1:8080`, set `X-Forwarded-For` to the address of the client, and block `/metrics`.

If your DNS provider offers a proxy (the orange cloud of Cloudflare), turn it off for this record. Otherwise the limit for login attempts sees the proxy instead of
the visitor.

## 4. Create a user for the dashboard

```sh
bash add-user.sh alice operator
```

The script asks for a password, adds the user to `deploy/admin/admin.properties`, and restarts the service. Run it again to change a password.

Open `https://panel.example.com`.

Without a domain, use an SSH tunnel from your own computer, and open `http://localhost:8080`:

```sh
ssh -N -L 8080:127.0.0.1:8080 <user>@<server>
```

## 5. Connect the game servers

In `servercore.properties` of every server on this machine:

```properties
server.id=survival-1
server.address=127.0.0.1:25566
redis.host=127.0.0.1
redis.username=servercore
redis.password=<content of deploy/secrets/redis_password>
storage.host=127.0.0.1
storage.username=servercore
storage.password=<content of deploy/secrets/database_password>
security.secret=<content of deploy/secrets/network_secret>
```

Instead of copying the values, a service can point to the files: `SERVERCORE_REDIS_PASSWORD_FILE=/path/to/redis_password`, and so on.

Backends should listen on `127.0.0.1` too (`server-ip=127.0.0.1` in `server.properties`), so that players only get in through the proxy. A unit for systemd
that restarts a server after a crash:

```ini
# /etc/systemd/system/minecraft@.service
[Unit]
Description=Minecraft server %i
After=network-online.target docker.service

[Service]
User=minecraft
WorkingDirectory=/srv/minecraft/%i
ExecStart=/usr/bin/java -Xms2G -Xmx2G -jar server.jar --nogui
# Long enough to save the worlds
TimeoutStopSec=120
# What Java returns after a normal stop by systemd
SuccessExitStatus=143
Restart=on-failure
RestartSec=10

[Install]
WantedBy=multi-user.target
```

Velocity does not know `--nogui`; leave it out for the proxy. ServerCore waits 30 seconds for the backends, which covers a restart of the machine; raise
`startup.timeout` if that is too short.

**Game servers on other machines:** connect the machines with WireGuard and set `BIND_ADDRESS` in `deploy/.env` to the address of this server in the VPN.
Without a VPN, Redis and MariaDB need TLS, which `compose.yml` does not set up.

## 6. Backups

```sh
bash deploy/backup.sh
```

This writes `deploy/backups/servercore-<date>.sql.gz` and deletes copies that are older than 14 days. With `mariadb-dump` on the machine it needs no rights for Docker.
Run it every night with `crontab -e`:

```
15 4 * * * bash $HOME/servercore/deploy/backup.sh >> $HOME/servercore/deploy/backups/backup.log 2>&1
```

Copy the backups and `deploy/secrets` to another machine. Restore:

```sh
gunzip -c backups/servercore-<date>.sql.gz | docker compose exec -T mariadb sh -c \
  'MYSQL_PWD="$(cat /run/secrets/database_root_password)" exec mariadb -uroot servercore'
```

Redis holds only current sessions, the registry, and durable messages that are on the way. It does not need a backup.

## 7. Update

```sh
git pull
bash deploy/backup.sh
cd deploy
docker compose build --pull admin
docker compose --profile https pull --ignore-buildable
docker compose --profile https up -d
```

Then replace the plugin jars and restart the game servers one after the other.

## Check that it works

| Check | Expected |
|---|---|
| `docker compose ps` | Everything is `healthy` or `running` |
| `curl -I https://panel.example.com` | `200`, with `strict-transport-security` |
| `curl -I https://panel.example.com/metrics` | `404` |
| From another computer: `nc -vz <address> 6379`, also 3306 and 8080 | No connection |
| `/servercore-proxy` on the proxy | `healthy`, all servers are listed |
| `sudo reboot` | After a minute everything runs again |

## Redis without Docker

The rule that `setup.sh` creates also works in your own `users.acl`. The whole integration suite passes with it:

```
user servercore on #<SHA-256 of the password> resetkeys resetchannels ~servercore:* &servercore:* -@all +@connection +@pubsub +@stream +@hash +@set +@string +@keyspace +eval +evalsha +time -@dangerous +info
```

`+info` is only for the details on the health page of the dashboard.

# ServerCore as a server of Pterodactyl

The egg in `deploy/pterodactyl` runs Redis, MariaDB and the dashboard in one container. All files are visible in the panel, and the console shows the
state. Use this instead of [Docker Compose](deployment.md), not together with it.

The [build workflow](https://github.com/Ztxkk/ServerCore/actions) runs the image with the restrictions of Pterodactyl on every change: read-only system,
user without rights, stop command, restart and restore of a backup.

## Installation

1. Build the image on the machine that runs Wings. It has no registry, so the name starts with `~` in the egg and Wings does not try to download it.

   ```sh
   docker build -f deploy/admin.Dockerfile --target pterodactyl -t servercore-pterodactyl:local .
   ```

   The build needs about 3 GB of memory. On a small machine, put the finished jar to `deploy/admin.jar` and add `--build-arg JAR_SOURCE=prebuilt`.
2. Import `deploy/pterodactyl/egg-servercore.json` in the panel under *Admin > Nests*.
3. Create three allocations with the IP `127.0.0.1`: 18080 for the dashboard, 16379 for Redis and 13306 for MariaDB. Wings binds them to the internal
   interface of Docker (`172.18.0.1` by default), so they are not reachable from the internet.
4. Create a server with this egg, 18080 as the default allocation, the other two as additional ones, and 1536 MB of memory.
5. Start it, and create a user in the console: `user <name> operator`. The password is shown once.
6. Let nginx forward your domain to `http://172.18.0.1:18080`. [nginx.conf](../deploy/nginx.conf) shows the headers that are needed. The dashboard
   must only be reachable through this proxy, because it trusts the address that the proxy sends.

To let other people link their networks, set the variables *Hosted networks*, *Operator* and *Contact address* of the server, or `admin.hosted-networks`,
`admin.operator` and `admin.contact` in `config/admin.properties`. See
[networks of other people](dashboard.md#networks-of-other-people).

## Console

| Command | Effect |
|---|---|
| `user <name> <viewer\|operator>` | creates a user, or gives an existing one a new password, and restarts the dashboard |
| `backup` | writes the database to `backups/` |
| `stop` | stops everything in the right order |

## Files

| Path | Content |
|---|---|
| `config/` | `admin.properties`, `servercore.properties` and extensions |
| `secrets/` | passwords and the network secret, created at the first start. Game servers need `redis_password`, `database_password` and `network_secret` |
| `backups/` | one copy of the database per day, deleted after 14 days |
| `database/`, `redis/` | the data itself. Do not change these files |
| `logs/` | output of MariaDB and Redis since the last start |

Everybody who can open the files of this server in the panel can read the passwords.

To restore a backup, copy it to `restore.sql.gz` in the main folder and restart the server. Copies in `backups/` are on the same disk as the database, so
download one from time to time.

To update, build the image again and restart the server.

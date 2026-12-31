# Installation

## Requirements

| | Minimum | Tested with |
|---|---|---|
| Java | 21 | 21, 25 and 26 (see [compatibility](compatibility.md)) |
| Redis | 6.2 | 8.12.2 |
| MariaDB | 10.11 | 11.8.10 |
| PostgreSQL (instead of MariaDB) | 14 | 17.7 |
| Paper, Folia | 1.21.11 | 1.21.11 and 26.3 |
| Velocity | 3.5.1 | 3.5.1 and 4.4.1 |

Newer Minecraft servers may need a newer Java than ServerCore does.

## 1. Redis and the database

For a test on your own computer:

```sh
docker compose -f deploy/compose.dev.yml up -d
```

This starts Redis and MariaDB on `127.0.0.1` with the password `servercore`. Use it for development only.

For a real network follow [deployment](deployment.md) or [Pterodactyl](pterodactyl.md), or set them up yourself:

- **Redis** needs a password or an ACL user, and `appendonly yes` if durable messages have to survive a restart of Redis.
  Set `maxmemory-policy noeviction`. Any other policy can silently delete messages and sessions.
- **MariaDB / PostgreSQL** needs an empty database and a user that owns it. ServerCore creates its tables, all with the
  prefix `sc_`.

  ```sql
  CREATE DATABASE servercore CHARACTER SET utf8mb4;
  CREATE USER 'servercore'@'%' IDENTIFIED BY '<password>';
  GRANT ALL PRIVILEGES ON servercore.* TO 'servercore'@'%';
  ```

Never make Redis or the database reachable from the internet. If game servers run on other machines, connect them through
a private network or a VPN such as WireGuard.

## 2. The plugin on Paper and Folia

1. Copy `ServerCore-*-paper.jar` into `plugins`. The same jar works on Paper and Folia.
2. Start the server once. ServerCore writes `plugins/ServerCore/servercore.properties` and disables itself, because
   `server.id` is missing.
3. Set at least:

   ```properties
   server.id=survival-1
   server.address=10.0.0.12:25566
   redis.host=10.0.0.10
   redis.password=<password>
   storage.host=10.0.0.10
   storage.password=<password>
   security.secret=<the same 64 characters on every server>
   ```

   Create the secret once with `openssl rand -hex 32`.
4. Restart. The log says `ServerCore is running as 'survival-1' (FOLIA) in network 'main'`.

Behind Velocity, `server.id` has to be the name of the server in `velocity.toml`.

## 3. The plugin on Velocity

1. Copy `ServerCore-*-velocity.jar` into `plugins`, start once, and edit `plugins/servercore/servercore.properties`
   as above. Proxies do not need `server.address`.
2. Restart.

What it does on the proxy:

- Servers with `server.address` are added to Velocity by themselves and are removed when the registry forgets them.
  Servers in `velocity.toml` are never changed.
- Players are not sent to servers that are full or in maintenance. At login the other servers of the `try` list are used
  instead. The permissions `servercore.bypass.full` and `servercore.bypass.maintenance` allow it anyway.
- The proxy keeps the sessions of its players.

Set up [player information forwarding](https://docs.papermc.io/velocity/player-information-forwarding/) of Velocity as usual.
ServerCore does not replace it, and without it anybody who reaches a server directly can pretend to be another player.

## 4. Check the network

| Command | Where | Permission |
|---|---|---|
| `/servercore` | Paper, Folia | `servercore.admin` (operators) |
| `/servercore-proxy` | Velocity | `servercore.admin` |
| `servercore link <address>`, `servercore unlink` | Console only, on Velocity with `servercore-proxy` | [Shows the network on the dashboard of somebody else](dashboard.md#networks-of-other-people) |

```
ServerCore API 0.1 on survival-1 - healthy
  database: OK (0.4 ms)
  redis: OK (0.3 ms)
  registry: Heartbeats are accepted (0.0 ms)
Servers:
  proxy-1 [VELOCITY] ONLINE, 12/500 players
  survival-1 [FOLIA] ONLINE, 12/300 players
```

## 5. Dashboard (optional)

See [dashboard and administration API](dashboard.md).

## Extensions

Put extension jars into the folder `extensions` next to `servercore.properties` and restart.

## Update

Read the [changelog](../CHANGELOG.md), then replace the jars and restart. Servers with different versions of ServerCore
can run together only if the changelog says so. Back up the database first: migrations are not reversed.

## Problems

| Message | Reason |
|---|---|
| `'server.id' is required` | The file is new. Edit it. |
| `The server ID '...' is used by another running server` | Two servers have the same ID. After a crash, the ID is free again after 15 seconds. |
| `Redis rejected the credentials or denied access` | Wrong password or user, or the ACL is too narrow. See [deployment](deployment.md). |
| `The database cannot be reached or all connections are busy` | Wrong address, firewall, or certificate. The next line in the log has the reason. |
| Messages are rejected, servers do not see each other | Different `security.secret` or `network.name`, or clocks that differ by more than 60 seconds. |

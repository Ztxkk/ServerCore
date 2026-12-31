# Dashboard and administration API

The administration service is a separate Java process. It joins the network as a server of type `STANDALONE`, records
history in the shared database, and serves an authenticated API, Prometheus metrics and a dashboard. ServerCore does not
need it: if it is stopped, nothing else changes, except that no history is recorded meanwhile. Run one per network;
a second one would record every event twice.

## Install

```sh
java -jar ServerCore-<version>-admin.jar admin/                     # creates admin/servercore.properties and admin.properties
# edit both files: at least server.id=admin, the backends and the secret
java -jar ServerCore-<version>-admin.jar user alice operator        # asks for a password, prints a line
# add the line to admin/admin.properties
java -jar ServerCore-<version>-admin.jar admin/
```

Open `http://localhost:8080`. For access from elsewhere put a reverse proxy with HTTPS in front of it, as in
[deployment](deployment.md). The service itself speaks plain HTTP.

## Roles

| Role | Rights |
|---|---|
| `viewer` | Sees everything, including addresses of servers and the history of players |
| `operator` | Can also switch the maintenance mode |

Users are lines in `admin.properties`. Restart the service after a change; this also ends all sessions.

## Configuration

| Key | Default | Meaning |
|---|---|---|
| `admin.listen`, `admin.port` | `127.0.0.1`, `8080` | |
| `admin.behind-proxy` | `false` | Takes the client address from the last entry of `X-Forwarded-For`. Only with a proxy that nobody can go around. |
| `admin.secure-cookies` | `true` | The cookie is sent only over HTTPS or to localhost |
| `admin.session-timeout` | `12h` | |
| `admin.sample-interval` | `30s` | |
| `admin.history-retention` | `30d` | |
| `admin.metrics-token` | – | Turns `/metrics` on, at least 32 characters |
| `admin.users.<name>` | – | `role:hash` |

## API

All paths start with `/api/v1`. Answers are JSON. Errors look like `{"code": "NOT_FOUND", "message": "..."}` with a
matching HTTP status.

| Method and path | Role | Content |
|---|---|---|
| `POST /login` | – | Body `{"username", "password"}`. Sets the session cookie, returns the role and `csrfToken` |
| `POST /logout` | any | Ends the session |
| `GET /session` | any | The user, the role and `csrfToken` |
| `GET /overview` | any | Network name and all servers with status, players and metrics |
| `PUT /servers/{id}/maintenance` | operator | Body `{"enabled": true}` |
| `GET /players/{name or UUID}` | any | Profile, current session, latest 25 visits |
| `GET /history?period=1h\|8h\|24h\|7d\|30d` | any | Averages per server: time, players, TPS, CPU, memory, messages sent and handled per second; and the latency of the backends |
| `GET /events?kind=&server=&player=&limit=&before=` | any | Newest first. `next` in the answer is the value of `before` for the next page |
| `GET /health` | any | Redis, database and registry with latency and details |

Outside of `/api/v1`:

| Path | Access | Content |
|---|---|---|
| `GET /healthz` | everybody | `OK` while the process runs |
| `GET /metrics` | bearer token | Prometheus text format |

Every request except `GET` needs the header `X-CSRF-Token` with the token of the session:

```sh
curl -c jar -H 'Content-Type: application/json' -d '{"username":"alice","password":"..."}' https://panel.example.com/api/v1/login
curl -b jar -X PUT -H 'Content-Type: application/json' -H 'X-CSRF-Token: <csrfToken>' \
     -d '{"enabled":true}' https://panel.example.com/api/v1/servers/survival-1/maintenance
```

## Prometheus

```yaml
scrape_configs:
  - job_name: servercore
    authorization: { credentials: "<admin.metrics-token>" }
    static_configs: [ { targets: ["admin:8080"] } ]
```

Useful values: `servercore_server_up`, `servercore_server_players`, `servercore_tps`, `servercore_cpu_load`,
`servercore_messaging_dropped`, `servercore_messaging_dead_lettered`, `servercore_component_up`.

## Security

See [SECURITY.md](../SECURITY.md). In short: passwords are stored as PBKDF2 hashes with 600,000 rounds, ten failed login attempts per
address in ten minutes, sessions as random tokens of which only a hash is kept, cookies with `HttpOnly`, `SameSite=Strict`
and `Secure`, CSRF tokens, and a strict content security policy without inline scripts. The dashboard loads nothing from
other sites.

## Limits

- Changes while the service is stopped are missing in the history. Player visits are not affected; the servers record them.
- Sessions are kept in memory, so a restart logs everybody out.
- There is no console access and no start or stop of servers. This is on purpose: the service then holds no rights that
  could take over a machine.

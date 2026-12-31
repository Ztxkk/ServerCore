# Dashboard and administration API

The administration service is a separate Java process. It joins the network as a server of type `STANDALONE`, records
history in the shared database, and serves an authenticated API, Prometheus metrics and a dashboard. ServerCore does not
need it: if it is stopped, nothing else changes, except that no history is recorded meanwhile. Run one per network;
a second one would record every event twice.

## Install

```sh
java -jar ServerCore-*-admin.jar admin/                     # creates admin/servercore.properties and admin.properties
# edit both files: at least server.id=admin, the backends and the secret
java -jar ServerCore-*-admin.jar user alice operator        # asks for a password, prints a line
# add the line to admin/admin.properties
java -jar ServerCore-*-admin.jar admin/
```

Open `http://localhost:8080`. For access from elsewhere put a reverse proxy with HTTPS in front of it, as in
[deployment](deployment.md). The service itself speaks plain HTTP.

## Roles

| Role | Rights |
|---|---|
| `viewer` | Sees everything, including addresses of servers and the history of players |
| `operator` | Can also switch the maintenance mode and remove linked networks |
| `owner` | An account of somebody else, see below. Sees only the networks that are linked to it |

Users are lines in `admin.properties`. Restart the service after a change; this also ends all sessions.

## Networks of other people

One dashboard can show networks that belong to other people. They keep their own Redis server and database; their network only sends reports over
HTTPS. Set `admin.hosted-networks` to the highest number of networks to turn this on.

1. The owner of a network types this into the console of **one** server, best the proxy. On Velocity the command is `servercore-proxy`.

   ```
   servercore link https://panel.example.com
   ```

2. The console prints an address with a code that works once, within 15 minutes. The owner opens it and creates an account, or logs in.
3. The servers appear within seconds. `servercore unlink` ends the reports.

What the dashboard receives every 15 seconds: ID, name, type, state, load, message counters and number of players of each server, and the
state of Redis and the database. It does **not** receive names of players, addresses, metadata or credentials. It cannot change
anything in the network.

- An owner sees only the own networks. Operators see a list of all linked networks and can remove them.
- An account can have several networks. Accounts can change their password, remove networks and delete themselves with all data.
- There is no email address, so a lost password cannot be reset. The owner runs the command again and creates a new account.
- Only the linked server reports. While it is down, the dashboard shows its whole network as unavailable.
- Load is stored every two minutes (four times `admin.sample-interval`). 100 servers need about 2 million rows for 30 days.
- A network can have up to 50 servers. The link is stored in `dashboard.properties` in the folder of the plugin.

You store data of other people. The dashboard therefore publishes a privacy policy at `/privacy` and terms of service at `/terms`, and links both on the
login page. They contain the name, address and email address from `admin.operator` and `admin.contact`; without these values the service
does not start with linked networks. The texts are in
[`privacy.html`](../servercore-admin/src/main/resources/dashboard/privacy.html) and
[`terms.html`](../servercore-admin/src/main/resources/dashboard/terms.html). They describe what the software and the documented installations do:
web server logs of up to 15 days, and backups of two weeks. They do not cover players of your own network, whose names and sessions the
dashboard shows to its users. Check the texts, change them if your installation differs, and find out what else your country requires. They are not legal advice.

Operators can delete an account on the page *Linked networks*, for example when somebody asks for it and has lost the password.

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
| `admin.hosted-networks` | `0` | How many networks of other people can be linked, `0` turns it off |
| `admin.operator`, `admin.contact` | – | Name with address, and email address of who runs the dashboard. Required for linked networks, and public |
| `admin.hosting` | – | Company and country of the server, for the privacy policy |
| `admin.report-interval` | `15s` | Time between two reports of a linked network |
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
| `GET /hosted`, `DELETE /hosted/{id}` | viewer, operator | Linked networks and accounts of other people |
| `DELETE /hosted/accounts/{name}` | operator | Deletes an account with its networks and history |
| `GET /registration` | – | Whether networks can be linked |
| `POST /links` | – | Used by the plugin. Body `{"network"}`, returns the code and the token |
| `POST /report` | token of the network | Used by the plugin |
| `POST /register` | – | Body `{"username", "password", "code"}`. Creates an account and links the network |
| `GET /networks`, `DELETE /networks/{id}`, `POST /networks/claim` | owner | The own networks. Body of the last one: `{"code"}` |
| `PUT /account`, `DELETE /account` | owner | Body `{"password", "newPassword"}` or `{"password"}` |

Owners use `/overview`, `/health`, `/history` and `/events` with `?network=<id>`, otherwise they get their first network.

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

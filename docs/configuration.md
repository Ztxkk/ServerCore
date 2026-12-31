# Configuration

Each server has one file, `servercore.properties`. It is created with explanations at the first start. A restart applies
changes. Unknown keys are reported in the log.

## Environment variables and secrets

Every value can also come from the environment, which has priority over the file:

| File | Environment |
|---|---|
| `redis.password=...` | `SERVERCORE_REDIS_PASSWORD=...` |
| `storage.password=...` | `SERVERCORE_STORAGE_PASSWORD_FILE=/run/secrets/db` (reads the value from that file) |

Dots and dashes become underscores. The lists `security.trusted-keys.*`, `security.allowed-senders.*` and `admin.users.*`
exist only in the file. Passwords and the secret never appear in the log. Make the file readable only for the user of the
server: `chmod 600 servercore.properties`.

Durations accept `ms`, `s`, `m`, `h` and `d`.

## All values

| Key | Default | Meaning |
|---|---|---|
| `server.id` | – | Unique ID, up to 64 letters, digits, dots, dashes, underscores. Required. |
| `server.name` | the ID | Display name |
| `server.address` | – | `host:port` for the proxies. If it is set, Velocity adds the server by itself. |
| `network.name` | `main` | Separates several networks on one Redis server |
| `redis.host`, `redis.port` | `127.0.0.1`, `6379` | |
| `redis.username`, `redis.password` | – | ACL user and password |
| `redis.tls` | `false` | Encrypts and checks the certificate and the host name |
| `redis.database` | `0` | |
| `redis.pool-size` | `8` | Connections for short commands. Subscriptions use their own. |
| `redis.timeout` | `2s` | For connecting and for one command |
| `storage.type` | `mariadb` | `mariadb`, `postgresql`, or the ID of a provider from an extension |
| `storage.host`, `storage.port` | `127.0.0.1`, default port | |
| `storage.database`, `storage.username`, `storage.password` | `servercore`, `servercore`, – | |
| `storage.tls` | `false` | Encrypts and checks the certificate and the host name |
| `storage.pool-size` | `8` | Connections per server. The database has to allow the sum of all servers. |
| `storage.timeout` | `5s` | For a connection and for network answers |
| `storage.table-prefix` | `sc_` | Must be the same on all servers |
| `security.mode` | `shared-secret` | Or `ed25519`, see [security](../SECURITY.md) |
| `security.secret` | – | At least 32 characters, the same on all servers |
| `security.previous-secret` | – | Accepted while you change the secret |
| `security.trusted-keys.<id>` | – | Public key of another server (ed25519) |
| `security.allowed-senders.<channel>` | everybody | Comma separated IDs that may send on a channel |
| `registry.heartbeat` | `5s` | |
| `registry.unavailable-after` | `15s` | At least twice the heartbeat, and longer than heartbeat plus `redis.timeout` |
| `registry.forget-after` | `7d` | Removes servers that never came back |
| `messaging.max-payload` | `262144` | Bytes |
| `messaging.publish-queue` | `10000` | Messages that wait to be sent. A full queue fails with `OVERLOADED`. |
| `messaging.subscriber-queue` | `1000` | Transient messages that wait for a handler. More are dropped. |
| `messaging.max-age` | `60s` | Older transient messages are rejected. Also the largest accepted clock difference. |
| `messaging.durable-retention` | `7d` | How long durable messages are kept |
| `messaging.stream-length` | `100000` | How many durable messages are kept per channel |
| `messaging.claim-after` | `60s` | After this time another member of a shared group takes over an unfinished message |
| `startup.timeout` | `30s` | How long to wait for Redis and the database |

`network.name`, `storage.*` (except the pool), `security.*` and `registry.*` have to match on all servers.

## Change the shared secret without downtime

1. On every server set `security.previous-secret` to the new secret, and restart one after the other. Now everybody accepts
   both.
2. On every server swap the two values, and restart one after the other. Now everybody signs with the new one.
3. Remove `security.previous-secret` everywhere.

## Connections with TLS

`redis.tls=true` and `storage.tls=true` check the certificate chain and the host name. Certificates of a public authority
work directly. For your own authority, give Java a trust store:

```sh
keytool -importcert -alias servercore -file ca.crt -keystore trust.p12 -storetype PKCS12 -storepass changeit
java -Djavax.net.ssl.trustStore=trust.p12 -Djavax.net.ssl.trustStorePassword=changeit -jar paper.jar
```

This replaces the default authorities for the whole Java process. MariaDB 11.4 and newer also works without a known
authority: the driver then checks the certificate with a proof that depends on the password of the user.

## Environment of the administration service

It uses the same `servercore.properties` plus `admin.properties`, see [dashboard](dashboard.md).

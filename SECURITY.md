# Security

## Report a problem

Please do not open a public issue. Use the [private vulnerability report](https://github.com/Ztxkk/ServerCore/security/advisories/new), and describe the version, the
setup and the steps. You get an answer before anything is published. Only the latest version gets fixes until 1.0.

## What ServerCore protects against

The network between the servers, Redis and the database counts as private but not as harmless. An attacker who can write
to Redis must not be able to act as a server.

| Threat | Protection |
|---|---|
| Forged or changed messages | Every message, registry entry and session is signed. The signature is checked before the content is read. |
| Repeated old messages | The signature covers time and ID. Old messages and known IDs are rejected. The IDs are lost at a restart; the time limit remains (60 s, or the retention time for durable messages). |
| Unsafe deserialization | JSON into one fixed class per channel. Class names never come from the network. No Java serialization. |
| Huge messages | Limit of 256 KiB, checked before decoding |
| A server that does more than it should | `security.allowed-senders.<channel>` limits who may send on a channel. Only reliable with `ed25519`, see below. |
| SQL injection | Only prepared statements. Table prefixes and column names are checked against a pattern. |
| Eavesdropping | TLS for Redis and the database, with a check of the certificate and the host name |
| Secrets in logs | Passwords, the secret and tokens are never logged. Error messages contain no host names. Debug logs of the drivers can. |
| Overload | Bounded queues everywhere, limits on retries, and time limits on every call |

## Identity of servers

`security.mode=shared-secret` (default): all servers sign with the same secret (HMAC-SHA256). This proves that a message comes
from *a member* of the network, but not from which one. A server that has been taken over can pretend to be any other.

`security.mode=ed25519`: each server has its own key in `identity.key`, and knows the public keys of the servers it trusts
(`security.trusted-keys.<id>`). A server that has been taken over can only act as itself, and is locked out by removing its key
from the others. Signing takes about 0.6 ms and checking 1.4 ms per message, compared to about 2 µs with the shared secret
([benchmarks](docs/benchmarks.md)). Use it to contain a server that has been taken over, and not for thousands of messages per second.

Every server needs access to the shared database, so a server that has been taken over can read and change player data in
both modes. One installation is meant for one owner. If you run untrusted plugins, or servers of somebody else, give them an installation of their own.

## Least privilege

- Redis: a user that may only use the keys and channels of ServerCore. [Deployment](docs/deployment.md) has a tested ACL.
- Database: a user that owns only the ServerCore database.
- The administration service runs without root and can only read, record history and switch the maintenance mode.
- `servercore.properties` and `identity.key` should be readable only for the user of the server.

## Administration API

- Passwords are stored as PBKDF2-HMAC-SHA256 with 600,000 rounds. Unknown users take as long as wrong passwords.
- Ten failed login attempts per address (per /64 network with IPv6) in ten minutes. A successful login does not reset them.
- Users of the installation are stored in a file. Accounts of owners are in the database, and only prepared statements read them. Tests send injections to the login and all
  other inputs, against MariaDB and PostgreSQL.
- Session tokens have 256 random bits, are stored as a hash, and expire. The cookie is `HttpOnly`, `SameSite=Strict` and `Secure`.
- Changes need a CSRF token and the role `operator`, and are written to the event history.
- The content security policy allows no inline scripts and no other sites. Names from the network are only inserted as text.
- Networks of other people (off by default): an account needs a code from the console of a server. Codes have 60 random bits, work once and
  expire after 15 minutes. Of codes and tokens only hashes are stored. Owners reach a separate part of the API, where every query is limited to a
  network of their account. Reports are checked and cut down to known values. Networks send only and accept no commands.
- `/metrics` needs its own token and is off by default.

The service speaks plain HTTP. Never publish its port directly; put a reverse proxy with HTTPS in front.

## Not covered

- Security of Minecraft itself: online mode, player information forwarding, and other plugins.
- Plugins and extensions run with full access to their server.
- Protection against denial of service from the internet.
- ServerCore has not been audited by a third party.

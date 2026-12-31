# Compatibility

"Tested" means that the automated tests of this repository ran against exactly this version. Anything else is unknown, even if it
probably works.

## Platforms

Last run: 31 December 2026, Windows, Java 26. Each server started with the jar that the build creates, and ran 19 checks (Paper, Folia) or 9 checks
(Velocity) inside the server, including the two examples.

| Platform | Version | Build | Database | Result |
|---|---|---|---|---|
| Paper | 1.21.11 | 133 | MariaDB | passed |
| Paper | 26.3 | 278 | PostgreSQL | passed |
| Folia | 1.21.11 | 14 | MariaDB | passed |
| Folia | 26.3 | 31 | PostgreSQL | passed |
| Velocity | 3.5.1 | 615 | MariaDB | passed |
| Velocity | 4.4.1 | 1 | PostgreSQL | passed |

A test with real player connections (protocol of 1.21.11) through Velocity 3.5.1 to Paper 1.21.11 and Folia 1.21.11 covered login,
change of server, maintenance mode, sessions, the coins example across servers, and shutdown. This test is not part of the repository.

ServerCore is compiled against Paper 1.21.11 and Velocity 3.5.1. Older versions are not supported. Versions between the tested ones,
and forks of Paper, are untested.

## Backends

| Backend | Tested | Needed at least | Why |
|---|---|---|---|
| Redis | 8.12.2 | 6.2 | `XAUTOCLAIM` |
| MariaDB | 11.8.10 | 10.11 | `UUID` type, long-term support |
| PostgreSQL | 17.7 | 14 | No newer feature is used. Version 14 itself gets no more updates since November 2026, so choose a newer one |

The minimum versions follow from the documentation of the commands that are used. They were not run. Valkey and other
replacements of Redis, Redis Cluster, Sentinel, and MySQL are untested.

## Java

The code is compiled for Java 21 and uses only its API (`--release 21`). The tests ran on Java 26. The workflow in
`.github/workflows` is set up for Java 21 and 25, but has not run yet.

## Checked by hand

| What | Result |
|---|---|
| TLS to Redis, MariaDB and PostgreSQL with a private authority | connects |
| TLS with a wrong host name, or an unknown authority | refused, except MariaDB with an unknown authority, which the driver checks through the password |
| Dashboard in Chromium, 375 to 1440 pixels wide, light and dark | works |

## Not tested

- The build of the jar inside of Docker and the Caddy profile: see the note in [deployment](deployment.md)
- The start of backends through Testcontainers
- The plugins on Linux, and anything on macOS. The administration service runs on Linux with Java 25.
- Other browsers
- Networks with more than eight servers, or with real players over a longer time

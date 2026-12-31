# Architecture

## Overview

```
 Velocity          Paper             Folia            Administration service
 +-----------+     +-----------+     +-----------+    +---------------------+
 | ServerCore|     | ServerCore|     | ServerCore|    | ServerCore + HTTP   |
 +-----+-----+     +-----+-----+     +-----+-----+    +----------+----------+
       |                 |                 |                     |
       +-----------------+--------+--------+---------------------+
                                  |
                    +-------------+--------------+
                    |                            |
              Redis: messages,            MariaDB or PostgreSQL:
              registry, sessions          players, data, history
```

There is no central ServerCore process. Every server runs the same core and talks only to Redis and the database. The
administration service is one more member of the network and can be missing.

## Modules

| Module | Content | Depends on |
|---|---|---|
| `servercore-api` | Public interfaces and records. No dependencies at all. | – |
| `servercore-common` | JSON, bounded executor, configuration, small helpers | api |
| `servercore-messaging` | Redis connection, signed envelopes, Pub/Sub, Streams | common |
| `servercore-storage` | Connection pools, transactions, migrations | common |
| `servercore-events` | Local and network events, on top of the messaging interface | common |
| `servercore-platform` | What the core needs from a platform | common |
| `servercore-servers` | Registry and heartbeats | messaging |
| `servercore-players` | Profiles, sessions, data, statistics | messaging |
| `servercore-core` | Configuration, start and stop of everything, extensions | all above |
| `servercore-paper`, `servercore-folia`, `servercore-proxy` | Platform adapters | core |
| `servercore-paper-plugin` | One jar for Paper and Folia | paper, folia |
| `servercore-sdk` | Helpers and an in-memory test network for plugin developers | api, events, platform |
| `servercore-admin` | Administration service | core |

Rules:

1. Dependencies only point upwards in this table. Gradle refuses cycles.
2. `servercore-api` has no dependencies and names no implementation class. A test compares its public signatures with
   a recorded list.
3. Bukkit, Folia and Velocity classes appear only in the platform adapters.
4. The services know the interfaces `Messaging`, `Events` and `Storage`, not each other. `servercore-core` connects them.

## Threads

Server threads (the main thread, Folia regions, Netty) never wait for Redis or the database. There are two exceptions,
both on purpose: ServerCore blocks while the plugin is enabled, so that dependent plugins find a working API, and for a
few seconds at most while it is disabled.

- Database and Redis calls run on virtual threads. A semaphore limits how many run at once, and a limit on waiting calls
  turns overload into an `OVERLOADED` error instead of growing memory.
- Results arrive as `CompletableFuture`. Callbacks run on a ServerCore thread, never on a server thread. Code that
  touches the game goes back through the scheduler.
- Each subscription handles its messages one after the other on its own virtual thread.
- Work on one player is put in sequence per UUID.

## Messages

Every message is a binary envelope: format, signature scheme, ID, time, channel version, channel, sender, target,
payload, signature. The receiver checks the size, the signature, the age, the sender and the ID *before* it looks at the
payload. Payloads are JSON for one fixed class per channel; class names never travel over the network.

| | Transient | Durable |
|---|---|---|
| Redis | Pub/Sub | Streams with consumer groups |
| Guarantee | at most once | at least once |
| Order | per sender | per stream; a shared group can handle messages in parallel |
| Slow handler | the oldest wait in a bounded queue, further ones are dropped and counted | the messages wait in Redis |
| Failing handler | logged and counted | repeated with growing pauses, then moved to `dead:<channel>` |
| Server is offline | missed | delivered later, within the retention time (7 days, 100,000 messages) |
| Crash of the receiver | missed | delivered again |

**Exactly once is not offered.** A server can crash after a handler has finished and before Redis knows. A list of
recent message IDs removes most duplicates, but only while the process runs. Handlers on durable channels have to
tolerate a repeated message, for example by using the message ID as a key in the database.

## Server registry

Each server writes a signed entry every 5 seconds. One Lua script stores the entry, records the time of the Redis clock,
removes forgotten servers and returns the whole registry, so a heartbeat costs one round trip and clocks of servers do
not matter.

```
STARTING -> ONLINE <-> MAINTENANCE        STOPPING -> OFFLINE
any state -- no heartbeat for 15 s --> UNAVAILABLE -- heartbeat --> previous state
```

- An entry belongs to one process. A second server with the same ID is refused until the first one has left or expired.
- After an outage of Redis every entry looks old. Servers keep the last known status of the others for one
  `registry.unavailable-after`, so an outage does not mark the whole network as unavailable.
- Maintenance is a set in Redis, separate from the entries, so it survives restarts.

## Players

| Data | Owner | Conflicts |
|---|---|---|
| Session | The proxy of the player, or the server if there is no proxy | Only the owner writes |
| Profile, history | The owner of the session | Written in sequence per player |
| Metadata, preferences | The database row with its revision | Compare and set. `update` repeats the change on the new value. Updates on one server wait for each other first |
| Statistics | The database row | Added up in memory for a second, then `amount = amount + ?` |

Values of players on a server are cached there. A change is announced to all servers, which then drop their copy. If the
announcement is lost, a cached value is at most 60 seconds old. Writes always check the revision in the database, so an
old cached value can be shown but never written back.

Sessions live in Redis for 60 seconds and are renewed by their owner, so they disappear if a proxy crashes.

## Folia

The scheduler has separate methods for global, location, entity and async tasks, and no "main thread" method. On Paper
they all lead to the main thread; on Folia to the owner of the region or entity. The platform tests move an entity
20,000 blocks away on a real Folia server and check that its task follows, that a region does not own a distant one,
and that Folia refuses access from the wrong thread.

Limits: a task at a location runs once that region is ticked, so it waits as long as the chunk is not loaded. Entity
tasks need the `retired` callback, because the entity can disappear first. TPS on Folia is the value of the slowest
region that has a player.

## Shutdown

`STOPPING` is announced, extensions are disabled in reverse order, sessions of the server are closed, statistics are
written, running handlers finish, `OFFLINE` is announced, and the connections are closed. A crash skips all of this;
then the timeouts above apply.

## Failures

| Failure | Effect |
|---|---|
| Redis is down | Messages fail with `UNAVAILABLE` after the retries. Player data and the database keep working. The last view of the network stays. Everything reconnects by itself. |
| The database is down | Player data and history fail with `UNAVAILABLE`. Messages and the registry keep working. |
| A server crashes | `UNAVAILABLE` after 15 s. Its unfinished durable messages of a shared group go to another member after 60 s. |
| Both are down at the start | ServerCore waits 30 s, then disables itself and says why. |

The reasons behind these choices are in the [decision records](docs/adr).

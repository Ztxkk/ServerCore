# ServerCore

[![Build](https://github.com/Ztxkk/ServerCore/actions/workflows/build.yml/badge.svg)](https://github.com/Ztxkk/ServerCore/actions/workflows/build.yml)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE)

**Build. Manage. Scale.** ServerCore is an infrastructure framework for Minecraft networks. It connects Velocity, Paper
and Folia servers through Redis and a shared database, and gives plugin developers one API for messaging, players,
servers, events, storage and scheduling.

Every owner of a network installs it on their own servers, with their own backends and dashboard. There is no shared or central service.

It is not a gameplay plugin. It has one command per platform, no menus and no ranks. It is what you build those on.

```java
ServerCore.api().players().getPlayer(uuid);                         // CompletableFuture<Optional<PlayerProfile>>
ServerCore.api().servers().getOnlineServers();                      // List<ServerInfo>, from memory
ServerCore.messaging().publish("network.announcement", message);    // CompletableFuture<PublishReceipt>
```

## What it does

| Area | Summary |
|---|---|
| Messaging | Typed, versioned and signed messages. Redis Pub/Sub (at most once) or Redis Streams (at least once, with retries and a dead-letter stream). |
| Players | Profiles, sessions, history, statistics, and synchronized metadata and preferences without lost updates. |
| Servers | Registration, discovery, heartbeats, capacity, maintenance mode, and detection of servers that stopped answering. |
| Storage | MariaDB or PostgreSQL behind one asynchronous interface, with pooling, transactions and migrations. |
| Events | Typed local and network events with priorities and versions. |
| Scheduling | One scheduler for global, region, entity and async tasks that is correct on Paper and on Folia. |
| Extensions | Modules that run on every platform, with dependencies and automatic cleanup. |
| Administration | An optional service with an authenticated API, a dashboard, Prometheus metrics and history. |

![The dashboard with a simulated network](docs/images/dashboard.jpg)

*The dashboard. The network and its history in this picture are simulated.*

## Status

Version 0.1.0-SNAPSHOT. Everything described here is implemented and tested, but it has not run on a public network
yet. The API may change until 1.0; see [API migration](docs/api-migration.md) for what is promised.
[Compatibility](docs/compatibility.md) lists what was tested and what was not.

## Quick start

You need Java 21 or newer, Redis 6.2 or newer, and MariaDB 10.11 or PostgreSQL 14 or newer.

1. Get the source: `git clone https://github.com/Ztxkk/ServerCore.git`
2. Start the backends. For a test on your own computer: `docker compose -f deploy/compose.dev.yml up -d`
3. Build the jars: `./gradlew assemble`

   | Jar | Goes to |
   |---|---|
   | `servercore-paper-plugin/build/libs/ServerCore-*-paper.jar` | `plugins` of Paper and Folia |
   | `servercore-proxy/build/libs/ServerCore-*-velocity.jar` | `plugins` of Velocity |
   | `servercore-admin/build/libs/ServerCore-*-admin.jar` | any computer (optional) |

4. Start each server once. ServerCore creates `servercore.properties` and explains every value in it. Set `server.id`,
   the backends, and the same `security.secret` everywhere, then restart.
5. Run `/servercore` on a server or `/servercore-proxy` on the proxy. It lists the network and the state of the backends.

The [installation guide](docs/installation.md) has the details.

## Use it in your plugin

```java
public record Announcement(String author, String text) {
    public Announcement {
        if (text == null || text.isBlank()) throw new IllegalArgumentException("text is missing");
    }
}

static final MessageChannel<Announcement> CHANNEL = MessageChannel.of("network.announcement", Announcement.class);

ServerCore.messaging().subscribe(CHANNEL, message ->                       // runs on a worker thread
        ServerCorePaper.scheduler().runGlobal(() -> Bukkit.broadcast(Component.text(message.payload().text()))));

ServerCore.messaging().publish(CHANNEL, new Announcement("Steve", "The event starts in five minutes"));
```

Read the [API guide](API.md) next. [servercore-examples](servercore-examples) has a complete plugin and an extension.

## Documentation

- For operators: [installation](docs/installation.md), [configuration](docs/configuration.md),
  [dashboard and administration API](docs/dashboard.md), [deployment on a server](docs/deployment.md) or [in Pterodactyl](docs/pterodactyl.md),
  [security](SECURITY.md), [compatibility](docs/compatibility.md)
- For plugin developers: [API guide](API.md), [API migration](docs/api-migration.md), [examples](servercore-examples)
- For contributors: [architecture](ARCHITECTURE.md), [decisions](docs/adr), [contributing](CONTRIBUTING.md),
  [benchmarks](docs/benchmarks.md), [changelog](CHANGELOG.md)

## Hosted dashboard

The author runs a dashboard for people who do not want to host one: <https://servercore.nexarium.de>. Type
`servercore link https://servercore.nexarium.de` into the console of your server to get an account
([how it works](docs/dashboard.md#networks-of-other-people)).

- [Privacy policy](https://servercore.nexarium.de/privacy): what is stored, why, for how long, and how to delete it
- [Terms of service](https://servercore.nexarium.de/terms)

They apply to this dashboard only. If you run ServerCore yourself, nothing is sent to the author.

## License

Copyright 2026 ZTXk. Licensed under the [Apache License 2.0](LICENSE). You may use, change and share ServerCore, also commercially, as long as you keep the license and the notices. The bundled
libraries have [their own licenses](THIRD-PARTY.md).

ServerCore is not an official Minecraft product. It is not approved by or associated with Mojang, Microsoft or PaperMC.

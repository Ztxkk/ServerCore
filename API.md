# API guide

Every type has Javadoc: `./gradlew :servercore-api:javadoc`. This guide shows how the parts work together.

## Set up a plugin

ServerCore is not published to a Maven repository yet. Run `./gradlew publishToMavenLocal` first.

```kotlin
repositories { mavenLocal() }
dependencies {
    compileOnly("dev.servercore:servercore-paper:0.1.0-SNAPSHOT")       // Paper and Folia, includes the API
    // compileOnly("dev.servercore:servercore-api:0.1.0-SNAPSHOT")      // Velocity and extensions
    testImplementation("dev.servercore:servercore-sdk:0.1.0-SNAPSHOT")  // in-memory network for tests
}
```

Declare the dependency, so that ServerCore starts first: `depend: [ServerCore]` in `plugin.yml`, or
`@Dependency(id = "servercore")` on Velocity. Do not shade `servercore-api`.

`ServerCore.api()` works from the moment your plugin is enabled.

## Rules that apply everywhere

- Everything that needs Redis or the database returns a `CompletableFuture`. Never call `join()` or `get()` on a server
  thread.
- All services can be used from any thread. Callbacks run on ServerCore threads, so go through the scheduler before you
  touch players, entities or blocks.
- A failed future contains a `ServerCoreException` with an `ErrorCode`. In callbacks it can be wrapped in a
  `CompletionException`.

| Code | Meaning | What to do |
|---|---|---|
| `INVALID` | Wrong argument, configuration or content | Fix the call |
| `NOT_FOUND` | Does not exist | Handle it |
| `CONFLICT` | Somebody else was faster | Read again and retry |
| `UNAUTHORIZED` | Signature or permission is missing | Check the configuration |
| `OVERLOADED` | A bounded queue is full | Slow down, try again later |
| `UNAVAILABLE` | Redis, the database or ServerCore cannot be reached | Try again later |
| `TIMEOUT` | No answer in time. It may still have happened | Check before you repeat |
| `CLOSED` | ServerCore is shutting down | Stop |
| `INTERNAL` | Unexpected. The cause has the details | Report it |

## Messaging

```java
record Trade(UUID buyer, UUID seller, long price) { }

// Pub/Sub: fast, but a server that is offline misses it.
MessageChannel<Trade> live = MessageChannel.of("shop.trade", Trade.class);
// Streams: kept until every server has handled it. Handlers can see a message twice.
MessageChannel<Trade> audited = MessageChannel.of("shop.trade-log", Trade.class).durable();

Subscription subscription = messaging.subscribe(audited, message -> store(message.id(), message.payload()));
messaging.publish(audited, new Trade(buyer, seller, 250)).whenComplete((receipt, failure) -> { ... });
messaging.publishTo("lobby-1", live, trade);                                   // one server
messaging.subscribe(audited, SubscribeOptions.sharedGroup("billing"), handler); // one server of the group handles it
subscription.close();
```

- Names have up to 100 lower-case letters, digits, dots, dashes and underscores. Start with the name of your plugin.
- `register(channel)` allows `publish("shop.trade", payload)` by name from other plugins.
- The receipt of a transient message tells how many servers got it. Zero is not an error.
- A server does not get its own messages unless you use `withReceiveOwn(true)` or a shared group.
- `ready()` completes when the subscription works. Transient messages from before are missed.

**Validate in the constructor.** It also runs when a message is received. If it throws, the message is rejected and
counted before your handler sees it.

**Change a payload.** Adding a field that may be `null` needs no new version, because unknown fields are ignored. For
other changes raise `withVersion(2)`. A receiver rejects versions that are newer than its own. To read older ones, use
`withCodec(...)`; `decode` is told the version of the message.

## Players

```java
players.getPlayer(uuid);            // profile: name, first and last seen, last server
players.findByName("Steve");        // latest player with this name
players.getSession(uuid);           // where a player is right now, on any server
players.getHistory(uuid, 20);       // latest visits

static final PlayerDataKey<Long> COINS = PlayerDataKey.metadata("myplugin", "coins", Long.class);
static final PlayerDataKey<String> LANGUAGE = PlayerDataKey.preference("myplugin", "language", String.class);

players.data().get(uuid, COINS);
players.data().update(uuid, COINS, coins -> Optional.of(coins.orElse(0L) + 50));  // never loses a change
players.data().compareAndSet(uuid, COINS, entry.revision(), 100L);                // fails with CONFLICT if it changed
players.statistics().increment(uuid, "myplugin.kills", 1);
```

The function in `update` can run several times, so it must not have side effects. Use `update` for everything that
depends on the old value; `get` followed by `set` can overwrite the change of another server.

An update that changes two players is not one transaction. `CoinService` in the examples takes from the sender first, so
a crash can lose coins but never double them. A real economy should use `storage().transaction` with a table of its own.

Keep values of your plugin elsewhere with `registerDataProvider("myplugin", provider)`.

## Servers

```java
servers.getOnlineServers();
servers.getServer("survival-1");
servers.findLeastLoaded(server -> server.id().startsWith("lobby-"));
servers.setMetadata("map", "castle");           // sent with the next heartbeat
servers.setMaintenance("survival-1", true);
servers.refresh();                              // reads the registry now
```

The lists come from memory and are at most one heartbeat (5 seconds) old. Changes of a status are announced at once.

## Events

A `ServerCoreEvent` stays on its server. A `NetworkEvent` can reach all servers.

```java
record ItemSold(UUID seller, String item) implements NetworkEvent { }
static final NetworkEventType<ItemSold> SOLD = new NetworkEventType<>("shop.sold", 1, ItemSold.class, Delivery.DURABLE);

events.register(SOLD);                                                   // on every server that sends or receives it
events.subscribe(ItemSold.class, (event, context) -> log(context.source(), event));
events.broadcast(new ItemSold(uuid, "diamond"));                         // this server and all others
events.publish(new CacheCleared());                                      // this server only
```

ServerCore itself sends `ServerStatusChangedEvent` (local, on every server), `PlayerSessionEvent` and
`PlayerDataChangedEvent` (network). Listeners run in the order `EARLY`, `NORMAL`, `LATE`. A failing listener does not stop
the others. ServerCore events are not Bukkit or Velocity events and cannot be cancelled.

## Scheduling

```java
RegionScheduler<Location, Entity> scheduler = ServerCorePaper.scheduler();
scheduler.runAtEntity(player, () -> player.sendMessage("Hello"), () -> { });    // second task: the player has left
scheduler.runAtLocation(location, () -> location.getBlock().setType(Material.STONE));
scheduler.runGlobal(() -> world.setTime(0));
scheduler.runAsyncRepeating(this::refresh, Duration.ZERO, Duration.ofMinutes(1));
```

| You touch | Use |
|---|---|
| A player or an entity | `runAtEntity` |
| Blocks or chunks | `runAtLocation` |
| Time, weather, the console, plugin state | `runGlobal` |
| Files, HTTP, calculations | `runAsync` |

This is correct on Paper and Folia. A `runGlobal` task that touches a block works on Paper and fails on Folia. Test on
Folia before you set `folia-supported: true`.

`Results.onEntity(future, scheduler, player, consumer)` in the SDK brings a result to the right thread.

## Storage

```java
storage.migrate("myplugin", List.of(Migration.of(1, "create the table",
        "CREATE TABLE myplugin_homes (uuid UUID NOT NULL PRIMARY KEY, world VARCHAR(64) NOT NULL)")));

storage.query(connection -> {
    try (PreparedStatement statement = connection.prepareStatement("SELECT world FROM myplugin_homes WHERE uuid = ?")) {
        statement.setObject(1, uuid);
        ...
    }
});
storage.transaction(connection -> { ... });     // repeated up to 3 times after a deadlock
```

Migrations run once per database, also if several servers start together. Never edit one that has been released: its
checksum is compared, and ServerCore refuses to start with a changed one. Add a new one instead. `storage.dialect()` helps
with the differences between MariaDB and PostgreSQL.

## Extensions

An extension is a jar in the folder `extensions` of ServerCore, and runs on Velocity, Paper and Folia alike. List your class
in `META-INF/services/dev.servercore.api.extensions.ServerCoreExtension`.

```java
public final class MyExtension implements ServerCoreExtension {
    @Override public ExtensionDescriptor descriptor() {
        return new ExtensionDescriptor("my-extension", "1.0", new ApiVersion(0, 1), List.of("other-extension"));
    }
    @Override public void onEnable(ExtensionContext context) {
        context.messaging().subscribe(CHANNEL, this::handle);   // ends with the extension
        context.own(openFile());                                // closed with the extension
    }
}
```

Return your own `StorageProvider` from `onLoad` to support another database. A plugin can register an extension with
`ServerCore.api().extensions().register(...)`. Extensions run with full access, like plugins: install only those you trust.

## Test your plugin

```java
try (TestNetwork network = new TestNetwork()) {
    ServerCoreApi lobby = network.addServer("lobby", PlatformType.PAPER);
    ServerCoreApi survival = network.addServer("survival", PlatformType.FOLIA);
    new CoinService(lobby).add(steve, 100).get();
    assertEquals(100, new CoinService(survival).balance(steve).get());
}
```

The network lives in memory and needs no backends. It covers messaging, events, servers and player data, with the same JSON
round trip as the real one. It has no database, so `storage()` is not available, and it does not simulate failures.

## Examples

[servercore-examples](servercore-examples) contains:

- **example-coins**, a plugin for Paper and Folia: `/coins` and `/pay <player> <amount>` work across servers.
- **example-announcer**, an extension for all platforms: logs announcements and warns about crashed servers.

Both are installed on real servers by the platform tests.

## Versions

`ServerCore.api().version()` returns the API version, which is separate from the version of the product. See
[API migration](docs/api-migration.md).

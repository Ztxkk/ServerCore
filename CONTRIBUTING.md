# Contributing

## Build

You need a JDK 21 or newer. Everything else comes with the Gradle wrapper.

```sh
./gradlew build                                     # compiles, runs the unit tests, builds all jars and Javadoc
```

`build` needs no backends. The tests below do, so they are separate tasks: a missing backend must never look like a passed test.

## Tests

| Task | What it does | Needs |
|---|---|---|
| `test` | Unit tests, API signatures | nothing |
| `integrationTest` | Messaging, storage, registry, players, the whole runtime and the administration API against real backends, including outages | Docker, or running backends |
| `platformTest` | Starts real Paper, Folia and Velocity servers with the built jars and runs checks inside them | server jars, running backends, the accepted Minecraft EULA |
| `microBenchmark`, `systemBenchmark` | See [benchmarks](docs/benchmarks.md) | nothing / running backends |

Without further settings, `integrationTest` starts containers with Testcontainers. To use your own backends:

```sh
docker compose -f deploy/compose.dev.yml --profile postgresql up -d
export SERVERCORE_TEST_REDIS=default:servercore@127.0.0.1:6379/0
export SERVERCORE_TEST_MARIADB=servercore:servercore@127.0.0.1:3306/servercore
export SERVERCORE_TEST_POSTGRESQL=servercore:servercore@127.0.0.1:5432/servercore
```

The format is `user:password@host:port/database`. Every test uses its own network name and table prefix. The tables stay
afterwards, so use a database that you can throw away.

For the platform tests put server jars from [papermc.io](https://papermc.io/downloads) into a folder. Their names have to start
with `paper-`, `folia-` or `velocity-` and contain the version.

```sh
export SERVERCORE_TEST_SERVER_JARS=/path/to/jars
export SERVERCORE_ACCEPT_MINECRAFT_EULA=true    # only if you accept https://aka.ms/MinecraftEULA
./gradlew platformTest
```

`-PtestLogLevel=info` shows the log of ServerCore in the integration tests. The console of each test server is in
`servercore-platform-tests/build/tmp/platformTest/<server>/console.log`.

## Change the public API

`ApiSignatureTest` fails when a signature in `servercore-api` changes. If the change is wanted:

```sh
SERVERCORE_UPDATE_API_SIGNATURES=true ./gradlew :servercore-api:test
```

Commit the changed list, describe the change in [API migration](docs/api-migration.md), and raise `ApiVersion.CURRENT` as described
there. Every public element needs Javadoc; the build checks it.

## Rules

- No Redis or database call on a server thread. No `join()` or `get()` in callbacks.
- No Bukkit, Folia or Velocity class outside of the platform adapters.
- Handle a failure or pass it on. An empty `catch` needs a comment that says why nothing is lost.
- Never put a value into SQL with `+`. Never log a credential.
- Never wait inside of `synchronized`. On Java 21 this blocks the carrier of a virtual thread. Use `ReentrantLock`.
- Bounded queues only. Every wait has a time limit.
- No new dependency for something the JDK can do.
- Comments explain why. `shortcut:` marks a known limit and says when to replace it.
- New behaviour needs a test that fails without it. Messaging, storage and scheduling are tested against the real thing.
- Decisions that are hard to change get a [record](docs/adr).

Add your change to the section "Unreleased" of the [changelog](CHANGELOG.md).

## License

Contributions are licensed under the [Apache License 2.0](LICENSE), like the rest of the project. Add a new bundled library to
[THIRD-PARTY.md](THIRD-PARTY.md), with its license text in `licenses`.

# Benchmarks

Measured on 31 December 2026 on a desktop computer with 8 cores and Windows, Java 26, Redis 8.12.2, MariaDB 11.8.10 and PostgreSQL 17.7. Everything ran on the
same computer, so there is no network delay. Real networks add the round trip between the machines to every latency. Use the numbers to
compare versions, not to plan hardware.

## Whole system

`./gradlew systemBenchmark` starts two complete ServerCore instances against real backends. It takes about half a minute.

| Operation | Median | 99 % | |
|---|---|---|---|
| Transient message, from `publish` to the handler on the other server | 185 µs | 367 µs | |
| Durable message, the same way | 310 µs | 422 µs | |
| Heartbeat and refresh of the registry | 276 µs | 378 µs | |
| Update of player data, MariaDB | 872 µs | 982 µs | read, change, compare and set |
| Update of player data, PostgreSQL | 335 µs | 425 µs | |
| Read of player data, MariaDB | 149 µs | 192 µs | |
| Read of player data, PostgreSQL | 114 µs | 140 µs | |
| Read of player data from the cache | < 1 µs | 2 µs | |

| Throughput, one sender and one receiver | Per second |
|---|---|
| Transient messages | 212,600 (205,000 to 252,000 in three runs) |
| Durable messages | 44,400 |
| Increments of statistics, collected in memory | about 1,000,000 (760,000 to 3,200,000) |

Databases ran with their default settings on an empty database. PostgreSQL and MariaDB flush to disk differently, so this is no comparison of
the two.

## Encoding and signing

`./gradlew microBenchmark` uses JMH. A small event with five fields:

| | Create and sign | Check and read | Memory |
|---|---|---|---|
| Shared secret (HMAC-SHA256) | 2.3 µs (± 3.8) | 1.2 µs (± 0.8) | 2.1 KB / 4.3 KB |
| Ed25519 | 623 µs (± 42) | 1,408 µs (± 340) | 16 KB / 58 KB |

The error of the first row is large, because the run is short. The difference between the two modes is what matters.

## What the measurements changed

- The registry needed 15 to 20 ms per refresh on Windows. `getProcessCpuLoad()` of the JVM blocks that long. The CPU load is now calculated
  from the used CPU time, and a refresh takes 0.3 ms.
- Durable messages were confirmed one by one, at 6,800 per second. Confirming each batch with one command raised this to 44,000.

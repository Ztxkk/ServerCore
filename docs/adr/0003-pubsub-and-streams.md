# 0003: Pub/Sub and Streams, and no promise of exactly-once delivery

**Status:** accepted, December 2026

## Context

Some messages are worthless a second later (chat, cache invalidation). Others must not be lost (purchases, punishments). Redis offers Pub/Sub, which is fast and forgets everything, and Streams, which store messages and track who has handled them.

## Decision

The channel decides: `TRANSIENT` uses Pub/Sub (at most once), `DURABLE` uses Streams with consumer groups (at least once). Failed messages are repeated by the same process, then moved to a dead-letter stream. Exactly-once delivery is not offered and not claimed.

## Consequences

- Handlers of durable channels have to tolerate duplicates. The documentation says so at every place where it matters.
- A list of recent IDs in memory removes most duplicates. It does not change the guarantee.
- Repeating in the same process keeps the order but blocks the channel of that server while it waits. Retries are therefore limited to a few seconds.
- Streams are limited in length and age, so a server that is away for more than a week misses messages.
- Redis 6.2 is the minimum because of `XAUTOCLAIM`.

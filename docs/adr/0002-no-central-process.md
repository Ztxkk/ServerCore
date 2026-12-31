# 0002: No central ServerCore process

**Status:** accepted, December 2026

## Context

A network could have one service that all servers talk to. It would be easy to reason about, but it is one more thing to run, and nothing works while it is down.

## Decision

Every server runs the same core. They coordinate through Redis and the database, which a network of this kind needs anyway.

## Consequences

- Installing a plugin is enough.
- Rules that concern everybody (unique IDs, removal of old servers) are enforced in Redis with atomic scripts, see [0005](0005-registry-script.md).
- Redis is the single point of failure for messages and the registry. Servers keep their last view during an outage.
- All servers need the credentials of the shared backends. A server that has been taken over can reach the shared data.

# 0005: The registry is one Lua script

**Status:** accepted, December 2026

## Context

Servers have to see each other, notice crashes, and never share an ID. Separate commands for writing, reading and cleaning would race, and comparing times of different servers would depend on their clocks.

## Decision

One script per heartbeat: check who owns the ID, store the signed entry, record the time of the Redis clock, remove forgotten servers, and return everything. The reader derives `UNAVAILABLE` from the age of the heartbeat. Changes are announced on a channel that only says "read again".

## Consequences

- A heartbeat costs one round trip and is atomic.
- A lost announcement only delays the news until the next heartbeat.
- The answer grows with the number of servers. With 100 servers it is about 100 KB every 5 seconds per server; much larger networks need to read only changes.
- All keys must be on the same Redis node, so Redis Cluster is not supported.

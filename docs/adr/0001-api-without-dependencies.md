# 0001: The API module has no dependencies

**Status:** accepted, December 2026

## Context

Plugins compile against ServerCore and run next to other plugins that bring their own libraries. If the API showed classes of Jedis, Gson or HikariCP, every update of those would be a change of the API, and versions would clash.

## Decision

`servercore-api` contains only interfaces, records and enums, and depends on nothing but the JDK. Platform types appear as type parameters (`RegionScheduler<L, E>`). Libraries are shaded and relocated in the plugins. A test compares the public signatures with a recorded list.

## Consequences

- Implementations can be replaced without a new API version.
- Databases are used through `java.sql`, which belongs to the JDK.
- Paper developers need `ServerCorePaper` to get a scheduler with the right types.
- Every wanted change of the API needs one extra step: updating the list.

# Changelog

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Until 1.0, minor versions can break the API.

## Unreleased

First version, API 0.1.

### Added

- Messaging over Redis Pub/Sub and Redis Streams: typed, versioned, signed, with retries, shared groups, a dead-letter stream
  and recovery after crashes.
- Server registry with heartbeats, discovery, capacity, metadata, maintenance mode and protection against duplicate IDs.
- Players: profiles, sessions, history, statistics, and synchronized metadata and preferences without lost updates.
- Storage on MariaDB and PostgreSQL with pooling, transactions and migrations.
- Local and network events with priorities.
- Schedulers for Paper and Folia, one jar for both.
- Velocity plugin: automatic registration of servers, maintenance mode and capacity.
- Extensions for all platforms.
- SDK with an in-memory test network, and two examples.
- Networks of other people on one dashboard: `servercore link <address>`, accounts, and strict separation.
- Privacy policy and terms of service for dashboards with accounts, and deletion of accounts by operators.
- Egg and image for Pterodactyl with Redis, MariaDB and the dashboard in one server.
- Administration service: authenticated API, dashboard, event history, statistics and Prometheus metrics.

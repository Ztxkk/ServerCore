# Architecture decision records

One file per decision that would be expensive to change. A record is not edited later; a new one replaces it.

| | Decision |
|---|---|
| [0001](0001-api-without-dependencies.md) | The API module has no dependencies |
| [0002](0002-no-central-process.md) | No central ServerCore process |
| [0003](0003-pubsub-and-streams.md) | Pub/Sub and Streams, and no promise of exactly-once delivery |
| [0004](0004-signed-envelopes.md) | Signed binary envelopes around JSON |
| [0005](0005-registry-script.md) | The registry is one Lua script |
| [0006](0006-player-data-revisions.md) | Player data uses revisions instead of locks |
| [0007](0007-one-scheduler.md) | One scheduler interface, one jar for Paper and Folia |
| [0008](0008-administration-service.md) | The administration service is a separate member of the network |

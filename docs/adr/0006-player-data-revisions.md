# 0006: Player data uses revisions instead of locks

**Status:** accepted, December 2026

## Context

Two servers can change the same player at the same time, most often while the player changes servers. A lock per player needs an owner, a timeout, and a decision about what happens when the owner crashes while the player waits.

## Decision

Each value has a revision in the database. A write names the revision it is based on and fails if it is outdated. `update` repeats the change with the new value. Values of players on the server are cached and dropped when a change is announced.

## Consequences

- No update is lost, no player waits for a timeout, and a crash leaves nothing to clean up.
- Functions passed to `update` can run several times and must not have side effects.
- Changes of two players are not one transaction.
- A cached value can be up to 60 seconds old if the announcement is lost. It cannot overwrite a newer one.

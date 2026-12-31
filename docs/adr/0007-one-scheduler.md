# 0007: One scheduler interface, one jar for Paper and Folia

**Status:** accepted, December 2026

## Context

Folia has no main thread. Each region has its own, and entities move between regions. Code written for the main thread of Paper fails there, often only sometimes.

## Decision

The interface has no method for a main thread. The caller says what the task touches: an entity, a location, global state, or nothing. The same calls work on Paper. One jar contains both adapters and chooses at the start. The Paper API already contains the schedulers of Folia, so the implementation is shared.

## Consequences

- Code that is correct on Folia is correct on Paper, but not the other way round. Plugins have to be tested on Folia.
- Entity tasks need a second callback for entities that are gone.
- The adapters are tested on real servers, because a mock would only confirm our own assumptions.

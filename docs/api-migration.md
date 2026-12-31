# API versions and migration

`ServerCore.api().version()` returns the version of the API, for example `0.1`. It is not the version of the product.

## Promise

- **Until 1.0** every minor version can break code. An extension that asks for `0.1` is refused by `0.2`.
- **From 1.0 on** a minor version only adds things. Removals and changes need a new major version, and are marked
  `@Deprecated` with a replacement for at least one minor version before.
- The API is everything in `servercore-api`, plus `ServerCorePaper` and `servercore-sdk`. All other classes are internal, even
  if they are public in Java. The administration API has its own version in the path, `/api/v1`.
- Interfaces such as `Players` are implemented by ServerCore, so new methods can be added to them. Interfaces you
  implement (`ServerCoreExtension`, `StorageProvider`, `PlayerDataProvider`, `MessageCodec`) only get new methods with a default.
- Record components are not added in minor versions, because that would break constructors.

`ApiSignatureTest` compares all public signatures with `servercore-api/src/test/resources/api-signatures.txt`. A change of the API
is therefore always visible in a review, and has to be described on this page.

## Formats between servers

The envelope of messages, the registry entries and the database schema are internal, but servers of different versions meet
there. The envelope has a format number, and unknown formats are rejected. The changelog says for each release whether old
and new servers can run together.

## Migration guides

### To 0.1

This is the first version. There is nothing to migrate.

<!-- Template for later versions:
### From 0.1 to 0.2
| Before | After | Reason |
|---|---|---|
-->

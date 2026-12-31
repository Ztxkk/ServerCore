# 0004: Signed binary envelopes around JSON

**Status:** accepted, December 2026

## Context

Everybody who can write to Redis could send messages. Checking a signature inside a JSON document means parsing untrusted input first, and agreeing on a canonical form.

## Decision

A message is a small binary structure with fixed fields, followed by the payload and a signature over all bytes before it. The receiver checks size, signature, age, sender and ID, and only then reads the payload. Payloads are JSON, read into the one class of the channel. HMAC with a shared secret is the default; Ed25519 with a key per server is the alternative.

## Consequences

- Forged input never reaches the JSON parser.
- Payloads stay readable for debugging. A custom codec can replace JSON.
- Clocks of the servers may differ by one minute at most.
- The shared secret does not tell servers apart. This is documented, and Ed25519 solves it at the price of about 2 ms per message.

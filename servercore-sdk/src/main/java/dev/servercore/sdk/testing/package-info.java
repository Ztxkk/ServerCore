/**
 * An in-memory ServerCore for unit tests of plugins. It needs no Redis, database or Minecraft server.
 *
 * <p>It keeps the rules that matter for correct plugins: payloads go through JSON, handlers run on other threads,
 * durable messages are retried and player data is versioned. It does not simulate latency, outages or restarts.
 */
package dev.servercore.sdk.testing;

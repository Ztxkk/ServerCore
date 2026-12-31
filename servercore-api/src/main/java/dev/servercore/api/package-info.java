/**
 * Public API of ServerCore.
 *
 * <p>Everything in {@code dev.servercore.api} and its sub-packages is covered by the compatibility
 * guarantees in {@code API.md}. Classes in any other {@code dev.servercore} package are internal.
 *
 * <h2>Threading</h2>
 * Methods that return a {@link java.util.concurrent.CompletableFuture} never block the caller. Their
 * continuations run on ServerCore worker threads, never on a Minecraft thread. Use
 * {@link dev.servercore.api.scheduler.PlatformScheduler} to get back to a thread that may touch
 * players, entities or worlds.
 *
 * <h2>Errors</h2>
 * Failed operations complete with, or throw, a {@link dev.servercore.api.ServerCoreException} whose
 * {@link dev.servercore.api.ErrorCode} tells the caller what kind of failure happened.
 */
package dev.servercore.api;

package dev.servercore.api;

// codeforge:ignore CF-M0501 -- the entry point names all services, and Events returns the shared Registration. Both are one artifact
import dev.servercore.api.events.Events;
import dev.servercore.api.extensions.Extensions;
import dev.servercore.api.messaging.Messaging;
import dev.servercore.api.players.Players;
import dev.servercore.api.scheduler.PlatformScheduler;
import dev.servercore.api.servers.Servers;
import dev.servercore.api.storage.Storage;
import java.util.concurrent.CompletableFuture;

/** All services of a running ServerCore instance. Every service is safe to use from any thread. */
public interface ServerCoreApi {

    /**
     * Returns the API version this instance implements.
     *
     * @return the version, always {@link ApiVersion#CURRENT} of the installed ServerCore
     */
    ApiVersion version();

    /**
     * Returns the player service.
     *
     * @return profiles, sessions, synchronized data and statistics
     */
    Players players();

    /**
     * Returns the server service.
     *
     * @return registry and discovery of the servers in the network
     */
    Servers servers();

    /**
     * Returns the messaging service.
     *
     * @return typed cross-server messaging
     */
    Messaging messaging();

    /**
     * Returns the event service.
     *
     * @return local and distributed events
     */
    Events events();

    /**
     * Returns the storage service.
     *
     * @return asynchronous access to the shared database
     */
    Storage storage();

    /**
     * Returns the extension service.
     *
     * @return the loaded extensions
     */
    Extensions extensions();

    /**
     * Returns the scheduler of the current platform. On Paper and Folia it also implements
     * {@link dev.servercore.api.scheduler.RegionScheduler}.
     *
     * @return the scheduler
     */
    PlatformScheduler scheduler();

    /**
     * Checks Redis and the database.
     *
     * @return the result; it completes normally even if a component is down
     */
    CompletableFuture<HealthReport> health();
}

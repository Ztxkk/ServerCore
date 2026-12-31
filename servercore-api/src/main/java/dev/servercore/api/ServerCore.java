package dev.servercore.api;

import dev.servercore.api.messaging.Messaging;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Static entry point for plugins.
 *
 * <pre>{@code
 * ServerCore.api().players().getPlayer(uuid);
 * ServerCore.api().servers().getOnlineServers();
 * ServerCore.messaging().publish(channel, message);
 * }</pre>
 *
 * <p>The API is available from the moment the ServerCore plugin has been enabled. Declare a dependency
 * on the {@code ServerCore} plugin so that the platform enables it first.
 */
public final class ServerCore {

    private static final AtomicReference<ServerCoreApi> INSTANCE = new AtomicReference<>();

    private ServerCore() {
    }

    /**
     * Returns the running instance.
     *
     * @return the API
     * @throws ServerCoreException with {@link ErrorCode#UNAVAILABLE} if ServerCore is not running
     */
    public static ServerCoreApi api() {
        ServerCoreApi api = INSTANCE.get();
        if (api == null) {
            throw new ServerCoreException(ErrorCode.UNAVAILABLE,
                    "ServerCore is not running. Is the ServerCore plugin installed, enabled and declared as a dependency?");
        }
        return api;
    }

    /**
     * Shortcut for {@code api().messaging()}.
     *
     * @return the messaging service
     */
    public static Messaging messaging() {
        return api().messaging();
    }

    /**
     * Installs the running instance. Called by the ServerCore runtime and by test kits, not by plugins.
     *
     * @param api the instance to expose
     * @return a registration that removes the instance again
     * @throws IllegalStateException if another instance is already installed
     */
    public static Registration install(ServerCoreApi api) {
        if (!INSTANCE.compareAndSet(null, java.util.Objects.requireNonNull(api, "api"))) {
            throw new IllegalStateException("A ServerCore instance is already installed");
        }
        return () -> INSTANCE.compareAndSet(api, null);
    }
}

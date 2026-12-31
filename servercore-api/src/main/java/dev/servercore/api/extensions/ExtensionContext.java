package dev.servercore.api.extensions;

import dev.servercore.api.ServerCoreApi;
import dev.servercore.api.events.Events;
import dev.servercore.api.messaging.Messaging;
import java.nio.file.Path;

/** Access of one extension to ServerCore. Remembers what the extension registers and cleans it up. */
public interface ExtensionContext {

    /**
     * Returns the full API. Close what you register through it, or pass it to {@link #own}.
     *
     * @return the API
     */
    ServerCoreApi api();

    /**
     * Returns the messaging service. Subscriptions and channels end with the extension.
     *
     * @return the messaging service
     */
    Messaging messaging();

    /**
     * Returns the event service. Listeners and event types end with the extension.
     *
     * @return the event service
     */
    Events events();

    /**
     * Returns the logger of the extension.
     *
     * @return the logger
     */
    System.Logger logger();

    /**
     * Returns the data folder of the extension. It exists.
     *
     * @return the folder
     */
    Path dataDirectory();

    /**
     * Closes a resource when the extension is disabled. Resources are closed in reverse order.
     *
     * @param resource the resource
     * @param <C>      its type
     * @return the same resource
     */
    <C extends AutoCloseable> C own(C resource);
}

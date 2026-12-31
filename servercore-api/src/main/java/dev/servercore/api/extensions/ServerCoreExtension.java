package dev.servercore.api.extensions;

import dev.servercore.api.storage.StorageProvider;
import java.util.List;

/**
 * A module that plugs into ServerCore.
 *
 * <p>There are two ways to add one:
 * <ul>
 *   <li>Put a jar into the {@code extensions} folder of ServerCore. The jar names the class in
 *       {@code META-INF/services/dev.servercore.api.extensions.ServerCoreExtension}. It works on every platform.
 *   <li>Call {@link Extensions#register} from a plugin.
 * </ul>
 *
 * <p>Lifecycle: {@link #onLoad}, {@link #onEnable}, {@link #onDisable}. Extensions are enabled after their
 * dependencies and disabled before them.
 */
public interface ServerCoreExtension {

    /**
     * Describes the extension.
     *
     * @return the descriptor, always the same
     */
    ExtensionDescriptor descriptor();

    /**
     * Called before ServerCore connects to the database. Only extensions from the {@code extensions} folder can
     * add storage providers. The API is not available yet.
     *
     * @return storage providers to add
     */
    default List<StorageProvider> onLoad() {
        return List.of();
    }

    /**
     * Starts the extension.
     *
     * @param context access to ServerCore
     * @throws Exception to abort. Everything registered through the context is removed, and extensions that
     *                   depend on this one are not enabled.
     */
    void onEnable(ExtensionContext context) throws Exception;

    /**
     * Stops the extension. Everything registered through the context is removed afterwards.
     *
     * @throws Exception is logged
     */
    default void onDisable() throws Exception {
    }
}

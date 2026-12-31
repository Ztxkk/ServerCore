package dev.servercore.api.extensions;

import dev.servercore.api.Registration;
import java.util.List;

/** The extensions of this server. */
public interface Extensions {

    /**
     * Enables an extension that is part of a plugin.
     *
     * @param extension the extension
     * @return disables the extension, and those that depend on it, when closed
     * @throws dev.servercore.api.ServerCoreException with {@code CONFLICT} if the ID is taken, {@code NOT_FOUND} if
     *         a dependency is not enabled, {@code INVALID} if the API version does not match, {@code INTERNAL} if
     *         the extension failed to start
     */
    Registration register(ServerCoreExtension extension);

    /**
     * Returns the enabled extensions.
     *
     * @return the descriptors in the order of activation
     */
    List<ExtensionDescriptor> enabled();
}

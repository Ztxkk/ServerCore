package dev.servercore.api.extensions;

import dev.servercore.api.ApiVersion;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Identity of an extension.
 *
 * @param id           unique ID, for example {@code myteam-economy}
 * @param version      version of the extension, for display only
 * @param apiVersion   ServerCore API version the extension was written against
 * @param dependencies IDs of extensions that must be enabled first
 */
public record ExtensionDescriptor(String id, String version, ApiVersion apiVersion, List<String> dependencies) {

    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");

    public ExtensionDescriptor {
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(apiVersion, "apiVersion");
        dependencies = List.copyOf(dependencies);
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Invalid extension ID '" + id + "'");
        }
    }
}

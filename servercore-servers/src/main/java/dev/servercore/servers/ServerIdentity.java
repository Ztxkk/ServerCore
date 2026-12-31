package dev.servercore.servers;

import dev.servercore.api.servers.PlatformType;
import java.util.Optional;

/**
 * What a server tells the network about itself and never changes while it runs.
 *
 * @param id       unique ID
 * @param name     display name
 * @param platform the platform
 * @param address  {@code host:port} for proxies, if configured
 */
public record ServerIdentity(String id, String name, PlatformType platform, Optional<String> address) {
}

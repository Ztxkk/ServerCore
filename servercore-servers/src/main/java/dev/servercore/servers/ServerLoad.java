package dev.servercore.servers;

import java.util.Map;

/**
 * Current measurements of this server.
 *
 * @param playerCount connected players
 * @param maxPlayers  capacity, 0 for unlimited
 * @param metrics     numeric values by name
 */
public record ServerLoad(int playerCount, int maxPlayers, Map<String, Double> metrics) {
}

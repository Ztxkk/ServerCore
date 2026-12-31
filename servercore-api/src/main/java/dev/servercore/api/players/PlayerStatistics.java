package dev.servercore.api.players;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Counters per player. Increments from different servers add up and never conflict.
 *
 * <p>Increments are collected for a short time and written in one batch. A crash loses the increments that were
 * not written yet; the returned future tells when they are safe.
 */
public interface PlayerStatistics {

    /**
     * Adds to a counter. This is cheap enough for frequent game events.
     *
     * @param uuid      the player
     * @param statistic name of the counter, for example {@code myplugin.wins}
     * @param delta     the amount, may be negative
     * @return completes when the change is stored in the database
     */
    CompletableFuture<Void> increment(UUID uuid, String statistic, long delta);

    /**
     * Reads all counters of a player.
     *
     * @param uuid the player
     * @return the stored counters; increments that are not written yet are missing
     */
    CompletableFuture<Map<String, Long>> get(UUID uuid);
}

package dev.servercore.paper;

import dev.servercore.api.scheduler.RegionScheduler;
import dev.servercore.api.servers.PlatformType;
import dev.servercore.platform.PlatformAdapter;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

/**
 * Paper adapter. The global thread takes a sample every second. Other threads only read the finished sample and never
 * call the server.
 */
public class PaperPlatform implements PlatformAdapter {

    private static final Duration SAMPLE_INTERVAL = Duration.ofSeconds(1);

    private record Sample(int players, int maxPlayers, Map<String, Double> metrics) {
    }

    private final PaperScheduler scheduler;
    private volatile Sample sample;

    public PaperPlatform(Plugin plugin) {
        this.scheduler = new PaperScheduler(plugin);
        this.sample = new Sample(0, Bukkit.getMaxPlayers(), Map.of());
    }

    /** Must be called while the plugin is being enabled. */
    public final void startSampling() {
        scheduler.runGlobalRepeating(this::takeSample, SAMPLE_INTERVAL, SAMPLE_INTERVAL);
    }

    private void takeSample() {
        Map<String, Double> metrics = new HashMap<>();
        measure(metrics);
        sample = new Sample(Bukkit.getOnlinePlayers().size(), Bukkit.getMaxPlayers(), Map.copyOf(metrics));
    }

    /** Adds the measurements of the platform. Runs on the global thread. */
    protected void measure(Map<String, Double> metrics) {
        metrics.put("tps", Math.min(20, Bukkit.getTPS()[0])); // Average of the last minute.
        metrics.put("mspt", Bukkit.getAverageTickTime());
    }

    @Override
    public PlatformType type() {
        return PlatformType.PAPER;
    }

    @Override
    public final RegionScheduler<Location, Entity> scheduler() {
        return scheduler;
    }

    @Override
    public final int playerCount() {
        return sample.players;
    }

    @Override
    public final int maxPlayers() {
        return sample.maxPlayers;
    }

    @Override
    public final Map<String, Double> metrics() {
        return sample.metrics;
    }

    @Override
    public final void close() {
        scheduler.close();
    }
}

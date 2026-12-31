package dev.servercore.folia;

import dev.servercore.api.servers.PlatformType;
import dev.servercore.paper.PaperPlatform;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Folia adapter. Folia has no single tick rate: each region ticks on its own. The adapter asks the region of every
 * player on the thread of that player and reports the slowest region, because that is where players notice lag.
 */
public final class FoliaPlatform extends PaperPlatform {

    /** Folia reports the averages of 5 s, 15 s, 1 min, 5 min and 15 min. */
    private static final int ONE_MINUTE = 2;

    private final Plugin plugin;
    /** Lowest rate reported since the last sample, or null if there was no player. */
    private final AtomicReference<Double> slowestRegion = new AtomicReference<>();

    public FoliaPlatform(Plugin plugin) {
        super(plugin);
        this.plugin = plugin;
    }

    public static boolean isFolia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** Publishes the answers to the last question and asks again. The global region must not read player regions. */
    @Override
    protected void measure(Map<String, Double> metrics) {
        double global = Math.min(20, Bukkit.getTPS()[ONE_MINUTE]);
        Double slowest = slowestRegion.getAndSet(null);
        metrics.put("tps", slowest == null ? global : slowest);
        metrics.put("tps.global-region", global);
        // The list of online players is safe to read from every thread; the players themselves are not.
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.getScheduler().run(plugin, task -> {
                double[] rates = Bukkit.getRegionTPS(player.getLocation());
                if (rates != null) {
                    slowestRegion.accumulateAndGet(Math.min(20, rates[ONE_MINUTE]),
                            (known, reported) -> known == null ? reported : Double.valueOf(Math.min(known, reported)));
                }
            }, null);
        }
    }

    @Override
    public PlatformType type() {
        return PlatformType.FOLIA;
    }
}

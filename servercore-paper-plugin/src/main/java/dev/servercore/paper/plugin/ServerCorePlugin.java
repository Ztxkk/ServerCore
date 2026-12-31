package dev.servercore.paper.plugin;

import dev.servercore.api.ServerCoreException;
import dev.servercore.core.ServerCoreConfig;
import dev.servercore.core.ServerCoreCommand;
import dev.servercore.core.ServerCoreRuntime;
import dev.servercore.folia.FoliaPlatform;
import dev.servercore.paper.PaperPlatform;
import dev.servercore.paper.PlayerListener;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.plugin.java.JavaPlugin;

/** Plugin for Paper and Folia. Picks the adapter at runtime. */
public final class ServerCorePlugin extends JavaPlugin {

    private ServerCoreRuntime runtime;

    /**
     * Connects before the server accepts players, so that plugins which depend on ServerCore find a working API. This
     * is the only place besides {@link #onDisable} where ServerCore blocks a server thread.
     */
    @Override
    public void onEnable() {
        try {
            ServerCoreConfig config = ServerCoreConfig.load(getDataPath());
            PaperPlatform platform = FoliaPlatform.isFolia() ? new FoliaPlatform(this) : new PaperPlatform(this);
            platform.startSampling();
            runtime = ServerCoreRuntime.start(config, platform, getDataPath());
        } catch (ServerCoreException e) {
            getSLF4JLogger().error("ServerCore is disabled: {}", e.getMessage(), e.getCause());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getServer().getPluginManager().registerEvents(new PlayerListener(runtime), this);
        // The first tick comes after all plugins and worlds are loaded.
        runtime.scheduler().runGlobal(runtime::ready);
    }

    @Override
    public void onDisable() {
        if (runtime != null) {
            runtime.close();
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] arguments) {
        ServerCoreCommand.run(runtime, sender instanceof ConsoleCommandSender, arguments).thenAccept(lines -> lines.forEach(sender::sendMessage));
        return true;
    }
}

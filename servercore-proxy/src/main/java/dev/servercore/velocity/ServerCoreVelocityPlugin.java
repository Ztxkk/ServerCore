package dev.servercore.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.ProxyServer;
import dev.servercore.api.ServerCoreException;
import dev.servercore.api.servers.ServerStatusChangedEvent;
import dev.servercore.core.ServerCoreConfig;
import dev.servercore.core.ServerCoreCommand;
import dev.servercore.core.ServerCoreRuntime;
import java.nio.file.Path;
import java.time.Duration;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

/** Plugin for Velocity. */
public final class ServerCoreVelocityPlugin {

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path directory;
    private ServerCoreRuntime runtime;

    @Inject
    public ServerCoreVelocityPlugin(ProxyServer proxy, Logger logger, @DataDirectory Path directory) {
        this.proxy = proxy;
        this.logger = logger;
        this.directory = directory;
    }

    /** Runs first, so that the API is ready when other plugins handle the same event. */
    @Subscribe(priority = Short.MAX_VALUE)
    public void onStart(ProxyInitializeEvent event) {
        try {
            runtime = ServerCoreRuntime.start(ServerCoreConfig.load(directory), new VelocityPlatform(proxy), directory);
        } catch (ServerCoreException e) {
            logger.error("ServerCore is not running: {}", e.getMessage(), e.getCause());
            return;
        }
        proxy.getEventManager().register(this, new PlayerListener(proxy, runtime));
        ServerSynchronizer synchronizer = new ServerSynchronizer(proxy, runtime.servers(), logger);
        runtime.events().subscribe(ServerStatusChangedEvent.class, (change, context) -> synchronizer.synchronize());
        // Also notices servers that changed their address or were forgotten.
        runtime.scheduler().runAsyncRepeating(synchronizer::synchronize, Duration.ZERO, Duration.ofSeconds(10));

        proxy.getCommandManager().register(proxy.getCommandManager().metaBuilder("servercore-proxy").plugin(this).build(),
                new SimpleCommand() {
                    @Override
                    public void execute(Invocation invocation) {
                        ServerCoreCommand.run(runtime, invocation.source() instanceof ConsoleCommandSource,
                                invocation.arguments()).thenAccept(lines -> lines.forEach(
                                line -> invocation.source().sendMessage(Component.text(line))));
                    }

                    @Override
                    public boolean hasPermission(Invocation invocation) {
                        return invocation.source().hasPermission("servercore.admin");
                    }
                });
        runtime.ready();
    }

    @Subscribe(priority = Short.MIN_VALUE)
    public void onStop(ProxyShutdownEvent event) {
        if (runtime != null) {
            runtime.close();
        }
    }
}

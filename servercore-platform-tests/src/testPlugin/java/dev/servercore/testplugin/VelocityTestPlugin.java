package dev.servercore.testplugin;

import static dev.servercore.testplugin.Checks.expect;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import dev.servercore.api.ServerCore;

/** Runs the checks inside Velocity. */
public final class VelocityTestPlugin {

    private final ProxyServer proxy;

    @Inject
    public VelocityTestPlugin(ProxyServer proxy) {
        this.proxy = proxy;
    }

    @Subscribe
    public void onStart(ProxyInitializeEvent event) {
        Checks checks = new Checks();
        checks.check("API is ready when dependent plugins start", ServerCore::api);
        Thread.ofPlatform().name("servercore-checks").start(() -> {
            CommonChecks.run(checks, () -> false);
            checks.check("discovered servers are added", () -> {
                String id = System.getProperty("servercore.test.discovered");
                for (int i = 0; i < 100 && proxy.getServer(id).isEmpty(); i++) {
                    Thread.sleep(100);
                }
                var address = proxy.getServer(id).orElseThrow().getServerInfo().getAddress();
                expect(address.getHostString().equals("127.0.0.1") && address.getPort() == 25599, "wrong address " + address);
            });
            checks.check("results are written", checks::write);
            proxy.shutdown();
        });
    }
}

package dev.servercore.core;

import dev.servercore.api.ServerCoreException;
import dev.servercore.common.Futures;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** The {@code /servercore} command of all platforms. */
public final class ServerCoreCommand {

    private static final String USAGE = "Usage: servercore, servercore link <address of the dashboard>, servercore unlink";

    private ServerCoreCommand() {
    }

    /**
     * Runs the command without blocking.
     *
     * @param console whether it was typed into the console. Only there it can link the network to a dashboard.
     * @return the lines to answer. Never fails.
     */
    public static CompletableFuture<List<String>> run(ServerCoreRuntime runtime, boolean console, String... arguments) {
        CompletableFuture<List<String>> result;
        if (arguments.length == 0) {
            result = StatusReport.create(runtime);
        } else if (!console) {
            result = CompletableFuture.completedFuture(List.of("Use this command in the console of the server."));
        } else if (arguments.length == 2 && arguments[0].equalsIgnoreCase("link")) {
            result = async(() -> runtime.dashboard().link(arguments[1]));
        } else if (arguments.length == 1 && arguments[0].equalsIgnoreCase("unlink")) {
            result = async(() -> runtime.dashboard().unlink());
        } else {
            result = CompletableFuture.completedFuture(List.of(USAGE));
        }
        return result.exceptionally(failure -> List.of(Futures.unwrap(failure) instanceof ServerCoreException known
                ? known.getMessage() : "The command failed: " + Futures.unwrap(failure)));
    }

    private static CompletableFuture<List<String>> async(java.util.function.Supplier<List<String>> work) {
        return CompletableFuture.supplyAsync(work, task -> Thread.ofVirtual().name("servercore-command").start(task));
    }
}

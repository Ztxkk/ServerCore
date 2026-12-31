package dev.servercore.admin;

import dev.servercore.api.ServerCoreException;
import dev.servercore.common.Settings;
import dev.servercore.core.ServerCoreConfig;
import dev.servercore.core.ServerCoreRuntime;
import dev.servercore.platform.StandalonePlatform;
import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.Locale;

/** Starts the administration service, or prints the configuration line of a new user. */
public final class AdminMain {

    private static final String USAGE = """
            Usage:
              java -jar servercore-admin.jar [folder]            Runs the service. The folder contains the configuration.
              java -jar servercore-admin.jar user <name> <role>  Asks for a password and prints the line for admin.properties.
                                                                 Roles: viewer, operator""";

    private AdminMain() {
    }

    public static void main(String[] args) throws IOException {
        try {
            if (args.length == 3 && args[0].equals("user")) {
                printUser(args[1], args[2]);
            } else if (args.length <= 1 && (args.length == 0 || !args[0].startsWith("-"))) {
                run(Path.of(args.length == 0 ? "." : args[0]));
            } else {
                System.err.println(USAGE);
                System.exit(2);
            }
        } catch (ServerCoreException e) {
            // The cause would only repeat the message, or show a host name.
            System.err.println("ServerCore Admin cannot start: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void run(Path directory) {
        // The HTTP server of the JDK waits forever for slow clients unless these limits are set.
        System.setProperty("sun.net.httpserver.maxReqTime", "15");
        System.setProperty("sun.net.httpserver.maxRspTime", "60");
        System.setProperty("jdk.httpserver.maxConnections", "500");

        AdminConfig config = AdminConfig.load(directory);
        ServerCoreRuntime runtime = ServerCoreRuntime.start(ServerCoreConfig.load(directory), new StandalonePlatform(), directory);
        AdminServer server;
        try {
            server = AdminServer.start(config, runtime);
        } catch (RuntimeException e) {
            runtime.close();
            throw e;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.close();
            runtime.close();
        }, "servercore-shutdown"));
        runtime.ready();
    }

    private static void printUser(String name, String roleName) throws IOException {
        if (!name.matches(AdminConfig.USER_PATTERN)) {
            throw Settings.invalid("user", "names have up to 32 letters, digits, dashes and underscores");
        }
        Role role = AdminConfig.role(roleName);
        System.err.println("Password (at least " + Passwords.MIN_LENGTH + " characters):");
        Console console = System.console();
        String password = null;
        if (console == null) {
            password = new BufferedReader(new InputStreamReader(System.in, Charset.defaultCharset())).readLine();
        } else if (console.readPassword() instanceof char[] typed) {
            password = new String(typed);
        }
        if (password == null || password.length() < Passwords.MIN_LENGTH) {
            throw Settings.invalid("password", "must have at least " + Passwords.MIN_LENGTH + " characters");
        }
        System.err.println("Add this line to " + AdminConfig.FILE_NAME + " and restart the service:");
        System.out.println(AdminConfig.USER_PREFIX + name + "=" + role.name().toLowerCase(Locale.ROOT) + ":"
                + Passwords.hash(password));
    }
}

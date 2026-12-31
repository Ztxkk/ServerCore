package dev.servercore.testplugin;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;

/** Runs checks one after another on a thread of its own and writes the results to a file for the test. */
final class Checks {

    interface Check {
        void run() throws Exception;
    }

    private static final Duration LIMIT = Duration.ofSeconds(15);

    private final ConcurrentLinkedQueue<String> results = new ConcurrentLinkedQueue<>();

    void check(String name, Check check) {
        try {
            check.run();
            results.add("PASS " + name);
            // codeforge:ignore CF-R0302 -- part of the test result
        } catch (Throwable e) {
            StringWriter trace = new StringWriter();
            e.printStackTrace(new PrintWriter(trace));
            results.add("FAIL " + name + ": " + trace.toString().replaceAll("\\R", " | "));
        }
    }

    static void expect(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(LIMIT.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Written under another name first, so that the test never reads half a file. */
    void write() throws IOException {
        Path file = Path.of(System.getProperty("servercore.test.results"));
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(temporary, List.copyOf(results));
        Files.move(temporary, file);
    }
}

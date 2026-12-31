package dev.servercore.benchmarks;

import dev.servercore.common.Json;
import dev.servercore.messaging.Ed25519Authenticator;
import dev.servercore.messaging.Envelope;
import dev.servercore.messaging.HmacAuthenticator;
import dev.servercore.messaging.MessageAuthenticator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/** Cost of turning a payload into signed bytes and back. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public class EnvelopeBenchmark {

    /** A typical small event. */
    public record Payload(UUID player, String name, long amount, List<String> tags) {
    }

    @Param({"hmac", "ed25519"})
    private String mode;

    private final Payload payload = new Payload(UUID.randomUUID(), "Steve", 1234, List.of("a", "b", "c"));
    private MessageAuthenticator authenticator;
    private byte[] sealed;

    @Setup
    public void setUp() throws IOException {
        authenticator = mode.equals("hmac") ? new HmacAuthenticator("benchmark-secret-0123456789abcdef", null)
                : new Ed25519Authenticator("a", Ed25519Authenticator.loadOrCreate(
                        Files.createTempDirectory("servercore-benchmark").resolve("identity.key")), Map.of());
        sealed = encode();
    }

    @Benchmark
    public byte[] encode() {
        return Envelope.create("benchmark", 1, "a", "", Json.write(payload).getBytes(StandardCharsets.UTF_8)).seal(authenticator);
    }

    @Benchmark
    public Payload decode() {
        return Json.read(new String(Envelope.open(sealed, authenticator).payload(), StandardCharsets.UTF_8), Payload.class);
    }
}

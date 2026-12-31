package dev.servercore.messaging;

import dev.servercore.api.ErrorCode;
import dev.servercore.api.ServerCoreException;
import dev.servercore.common.BoundedExecutor;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import redis.clients.jedis.ConnectionPoolConfig;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.RedisClient;
import redis.clients.jedis.SslOptions;
import redis.clients.jedis.SslVerifyMode;
import redis.clients.jedis.exceptions.JedisAccessControlException;
import redis.clients.jedis.exceptions.JedisConnectionException;
import redis.clients.jedis.exceptions.JedisDataException;

/** Owns all Redis connections of a server. */
public final class RedisConnection implements AutoCloseable {

    /** Reads that wait for data must produce something within this time, or the connection counts as dead. */
    static final Duration BLOCKING_READ_LIMIT = Duration.ofSeconds(30);

    private static final int MAX_PENDING = 4096;

    private final String prefix;
    private final RedisClient commands;
    private final RedisClient blocking;
    private final BoundedExecutor executor;

    public RedisConnection(RedisSettings settings) {
        this.prefix = "servercore:" + settings.network() + ":";
        this.commands = client(settings, settings.poolSize());
        // One connection per durable subscription plus one for Pub/Sub, so the pool itself has no limit.
        this.blocking = client(settings, -1);
        this.executor = new BoundedExecutor("redis", MAX_PENDING, Duration.ofSeconds(5), RedisConnection::translate);
    }

    private static RedisClient client(RedisSettings settings, int poolSize) {
        int timeout = Math.toIntExact(settings.timeout().toMillis());
        ConnectionPoolConfig pool = new ConnectionPoolConfig();
        pool.setMaxTotal(poolSize);
        pool.setMaxIdle(Math.max(poolSize, 4));
        pool.setMinIdle(0);
        pool.setMaxWait(settings.timeout());
        pool.setJmxEnabled(false);
        var config = DefaultJedisClientConfig.builder()
                .user(settings.username())
                .password(settings.password())
                .database(settings.database())
                .connectionTimeoutMillis(timeout)
                .socketTimeoutMillis(timeout)
                .blockingSocketTimeoutMillis(Math.toIntExact(BLOCKING_READ_LIMIT.toMillis()));
        if (settings.tls()) {
            // Checks the certificate chain and the host name.
            config.sslOptions(SslOptions.builder().sslVerifyMode(SslVerifyMode.FULL).build());
        }
        return RedisClient.builder()
                .hostAndPort(settings.host(), settings.port())
                .poolConfig(pool)
                .clientConfig(config.build())
                .build();
    }

    /** Runs commands on a worker thread. */
    public <T> CompletableFuture<T> async(Function<RedisClient, T> work) {
        return executor.submit(() -> work.apply(commands));
    }

    /** Client for short commands. Blocks; only for worker threads. */
    public RedisClient commands() {
        return commands;
    }

    /** Client for commands that wait for data. */
    RedisClient blocking() {
        return blocking;
    }

    /** Builds a key that belongs to the network. */
    public String key(String kind, String name) {
        return prefix + kind + ":" + name;
    }

    /** Checks the connection and returns the latency. */
    public CompletableFuture<Duration> ping() {
        return async(client -> {
            long start = System.nanoTime();
            client.ping();
            return Duration.ofNanos(System.nanoTime() - start);
        });
    }

    /** Converts a Redis failure. The message contains no host name or credential. */
    public static ServerCoreException translate(Throwable failure) {
        return switch (failure) {
            case ServerCoreException known -> known;
            case JedisAccessControlException e ->
                    new ServerCoreException(ErrorCode.UNAUTHORIZED, "Redis rejected the credentials or denied access", e);
            case JedisConnectionException e -> new ServerCoreException(ErrorCode.UNAVAILABLE, "Redis cannot be reached", e);
            case JedisDataException e when String.valueOf(e.getMessage()).startsWith("NOPERM") ->
                    new ServerCoreException(ErrorCode.UNAUTHORIZED, "The Redis user lacks a permission", e);
            case JedisDataException e when String.valueOf(e.getMessage()).matches("(?s)(LOADING|OOM|READONLY|MASTERDOWN).*") ->
                    new ServerCoreException(ErrorCode.UNAVAILABLE, "Redis cannot accept the command right now", e);
            // The pool reports an exhausted wait time as a plain JedisException.
            case redis.clients.jedis.exceptions.JedisException e when e.getCause() instanceof java.util.NoSuchElementException ->
                    new ServerCoreException(ErrorCode.OVERLOADED, "All Redis connections are busy", e);
            default -> new ServerCoreException(ErrorCode.INTERNAL, "Redis operation failed", failure);
        };
    }

    @Override
    public void close() {
        executor.close();
        blocking.close();
        commands.close();
    }
}

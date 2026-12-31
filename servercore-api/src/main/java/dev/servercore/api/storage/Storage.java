package dev.servercore.api.storage;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Asynchronous access to the shared database. All work runs on worker threads. The number of waiting operations
 * is limited; beyond it, operations fail with {@code OVERLOADED}.
 */
public interface Storage {

    /**
     * Returns the dialect of the configured database.
     *
     * @return the dialect
     */
    SqlDialect dialect();

    /**
     * Runs work in auto-commit mode.
     *
     * @param work the work
     * @param <R>  type of the result
     * @return the result
     */
    <R> CompletableFuture<R> query(SqlFunction<R> work);

    /**
     * Runs work in a transaction. It is committed when the function returns and rolled back when it throws. If
     * the database reports a deadlock or serialization failure, the function runs again, up to three times.
     *
     * @param work the work
     * @param <R>  type of the result
     * @return the result
     */
    <R> CompletableFuture<R> transaction(SqlFunction<R> work);

    /**
     * Applies the migrations that are missing. Only one server at a time changes the schema; others wait.
     *
     * @param namespace  owner of the schema, usually the plugin name in lower case
     * @param migrations all migrations of the namespace, in ascending order
     * @return the number of migrations that were applied; fails with {@code INVALID} if an applied migration was
     *         edited
     */
    CompletableFuture<Integer> migrate(String namespace, List<Migration> migrations);
}

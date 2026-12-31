package dev.servercore.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.servercore.api.ServerCoreException;
import dev.servercore.api.storage.SqlDialect;
import java.util.List;
import org.junit.jupiter.api.Test;

class UpsertsTest {

    private static final List<SqlDialect> DIALECTS = JdbcStorage.builtInProviders().stream().map(provider -> provider.dialect()).toList();

    @Test
    void namesThatAreNotPlainIdentifiersAreRefused() {
        List<String> id = List.of("id");
        for (SqlDialect dialect : DIALECTS) {
            for (String name : List.of("", "a b", "a;DROP TABLE x", "a) VALUES (1) -- ", "a`", "a\"", "a'", "1a", "a.b.c", "a\n", "ä")) {
                assertThrows(ServerCoreException.class, () -> dialect.upsert(name, id, List.of(), id, List.of()), name);
                assertThrows(ServerCoreException.class, () -> dialect.upsert("t", List.of(name), List.of(), id, List.of()), name);
                assertThrows(ServerCoreException.class, () -> dialect.upsert("t", id, List.of(name), id, List.of()), name);
                assertThrows(ServerCoreException.class, () -> dialect.upsert("t", id, List.of(), List.of(name), List.of()), name);
                assertThrows(ServerCoreException.class, () -> dialect.upsert("t", id, List.of(), List.of(), List.of(name)), name);
            }
        }
    }

    @Test
    void plainAndQualifiedTablesAreAccepted() {
        assertEquals("INSERT INTO shop.sc_coins (id, Amount_2) VALUES (?, ?)",
                Upserts.insert("shop.sc_coins", List.of(List.of("id"), List.of("Amount_2"))));
    }
}

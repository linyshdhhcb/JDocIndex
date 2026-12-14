package dev.docindex.rag.adapters;

import dev.docindex.rag.jdbc.JdbcRagKeys;
import dev.docindex.rag.jdbc.JdbcRagIndex;
import dev.docindex.rag.*;
import org.h2.jdbcx.JdbcDataSource;
import org.h2.tools.Server;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletableFuture;

import static dev.docindex.rag.jdbc.JdbcRagIndex.Action.*;
import static org.junit.jupiter.api.Assertions.*;

public class SharedGrantTest {
    private static final EmbeddingModel MODEL = EmbeddingModel.characterNgrams(64);

    private static JdbcDataSource database(String url) {
        var db = new JdbcDataSource();
        db.setURL(url);
        db.setUser("sa");
        return db;
    }

    @Test void hierarchicalBudget(@TempDir Path root) throws Exception {
        var db = database("jdbc:h2:file:" + root.resolve("quota"));
        JdbcRagKeys.install(db);
        var issuer = new JdbcRagKeys(db, MODEL);
        var key = issuer.issue("t", "books", new JdbcRagKeys.Policy(Set.of(QUERY), Map.of()),
                Instant.now().plusSeconds(90));
        var session = issuer.session(key.token());
        issuer.configureTenant("t", 1, 4);
        issuer.configureCredential("t", session.principal(), 1, 2);
        try (var first = session.reserve("t", "books", 0, 0, 2)) {
            assertTrue(first.renew());
            assertNull(JdbcRagKeys.reserveHost(db, "t", "notes", 0, 0));
        }
        assertNull(session.reserve("t", "books", 0, 0));
        try (var other = JdbcRagKeys.reserveHost(db, "t", "notes", 0, 0, 2)) {
            assertNotNull(other);
        }
        assertNull(JdbcRagKeys.reserveHost(db, "t", "books", 0, 0));
    }

    @Test void secondJvmObservesRevocation(@TempDir Path root) throws Exception {
        var local = database("jdbc:h2:file:" + root.resolve("catalog").toAbsolutePath());
        JdbcRagIndex.install(local);
        JdbcRagKeys.install(local);
        var server = Server.createTcpServer("-tcpPort", "0", "-baseDir", root.toString(), "-ifExists").start();
        try {
            var url = "jdbc:h2:tcp://127.0.0.1:" + server.getPort() + "/./catalog";
            var issuer = new JdbcRagKeys(database(url), MODEL);
            var grant = new JdbcRagKeys.Policy(Set.of(QUERY), Map.of("visible", Set.of(SEARCH, PUT)));
            assertThrows(IllegalArgumentException.class, () -> issuer.issue("tenant", "books", grant, Instant.EPOCH));
            var key = issuer.issue("tenant", "books", grant, Instant.now().plusSeconds(120));
            var index = issuer.authenticate(key.token());
            index.put("visible", 1, "sample", Splitters.recursive(32));
            assertThrows(SecurityException.class, () -> index.delete("visible", 2));
            assertThrows(SecurityException.class, () -> index.put("other", 1, "secret", Splitters.recursive(32)));
            issuer.configureQuota("tenant", "books", 1, 0);
            var session = issuer.session(key.token());
            var held = session.reserve("tenant", "books", 0, 0);
            assertNotNull(held);
            var other = issuer.issue("other", "books", grant, Instant.now().plusSeconds(120));
            try (var independent = issuer.session(other.token()).reserve("other", "books", 1, 1)) {
                assertNotNull(independent);
            }
            var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", System.getProperty("java.class.path") + java.io.File.pathSeparator
                    + System.getProperty("jdk.module.path", ""), SharedGrantTest.class.getName(), url)
                    .redirectError(ProcessBuilder.Redirect.INHERIT).start();
            try {
                var out = process.outputWriter();
                out.write(key.token() + "\n");
                out.flush();
                var ready = CompletableFuture.supplyAsync(() -> {
                    try { return process.inputReader().readLine(); }
                    catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                });
                assertEquals("ready", ready.get(30, TimeUnit.SECONDS));
                try (var c = database(url).getConnection(); var s = c.createStatement()) {
                    assertEquals(1, s.executeUpdate("UPDATE jdi_permit_v1 SET expires_ms=0"));
                }
                assertFalse(held.renew());
                try (var next = session.reserve("tenant", "books", 0, 0)) {
                    assertNotNull(next);
                    held.close();
                    assertNull(session.reserve("tenant", "books", 0, 0));
                }
                assertTrue(issuer.revoke(key.id()));
                assertFalse(issuer.revoke(key.id()));
                out.write("next\n");
                out.flush();
                assertTrue(process.waitFor(30, TimeUnit.SECONDS));
                assertEquals(0, process.exitValue());
            } finally { process.destroyForcibly(); }
        } finally { server.stop(); }
    }

    public static void main(String[] args) throws Exception {
        var replica = new JdbcRagKeys(database(args[0]), MODEL);
        var input = new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
        var token = input.readLine();
        var bound = replica.authenticate(token);
        assertEquals("sample", bound.search("sample", 1).getFirst().passage().text());
        assertNull(replica.session(token).reserve("tenant", "books", 0, 0));
        System.out.println("ready");
        assertEquals("next", input.readLine());
        assertThrows(SecurityException.class, () -> bound.search("sample", 1));
        assertThrows(SecurityException.class, () -> replica.authenticate(token));
        assertThrows(SecurityException.class, () -> bound.put("visible", 2, "bad", Splitters.recursive(32)));
    }
}

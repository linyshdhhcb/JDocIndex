package dev.docindex.app;

import dev.docindex.rag.EmbeddingModel;
import dev.docindex.rag.Splitters;
import dev.docindex.rag.VectorStore;
import dev.docindex.rag.adapters.PgVectors;
import dev.docindex.rag.adapters.RagIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(IsolatedIndexDatabase.class)
@EnabledIfEnvironmentVariable(named = "DOCINDEX_TEST_JDBC_URL", matches = ".+")
class RagPgIT {
    @Test void persistAndReplace(@TempDir Path dir) throws Exception {
        var db = PostgresIngestIT.testDatabase();
        IndexDatabase.migrate(db);
        var model = EmbeddingModel.characterNgrams(128);
        VectorStore.Factory pg = (name, dim) -> new PgVectors(db, name, dim);
        var splitter = Splitters.recursive(40);
        String collection;
        try (var index = RagIndex.open(dir, "a", model, pg)) {
            collection = index.collection();
            index.put("a", 1, "red kite", splitter);
            index.put("b", 1, "yellow bird", splitter);
            assertEquals("b", index.nearest("yellow bird", 1).getFirst().passage().source());
        }
        try (var index = RagIndex.open(dir, "a", model, pg)) {
            assertEquals(collection, index.collection());
            assertEquals("a", index.nearest("red kite", 1).getFirst().passage().source());
            index.put("a", 2, "blue sky", splitter);
            index.delete("b", 2);
            index.rebuild();
            assertEquals("blue sky", index.nearest("red kite", 5).getFirst().passage().text());
            try (var c = db.getConnection(); var s = c.createStatement();
                 var rows = s.executeQuery("SELECT count(*) FROM public." + VectorStore.collectionName(collection))) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
        }
    }
}

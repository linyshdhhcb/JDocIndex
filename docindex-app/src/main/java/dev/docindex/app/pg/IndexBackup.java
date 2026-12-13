package dev.docindex.app.pg;

import dev.docindex.app.*;
import dev.docindex.app.jdbc.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.api.DocumentChunk.Scope;
import dev.docindex.core.parser.FrozenIndexDocument;
import dev.docindex.store.postgres.PostgresMaintenance;
import org.postgresql.ds.PGSimpleDataSource;

import static dev.docindex.app.ArchiveFiles.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/** One PostgreSQL snapshot for both project schemas and their immutable file references. */
public final class IndexBackup {
    private static final ObjectMapper JSON = new ObjectMapper();
    public static Report backup(PGSimpleDataSource db, Path data, Path destination, Path bin)
            throws SQLException, IOException, InterruptedException {
        Path root = data.toRealPath();
        Path archive = destination.toAbsolutePath().normalize();
        if (archive.startsWith(root)) throw new IOException("Backup must be outside managed data");
        try (var lease = PostgresMaintenance.lease(db, null, false)) {
            if (lease == null) throw new IOException("Maintenance already running");
            Files.createDirectory(archive);
            Path files = Files.createDirectory(archive.resolve("data"));
            List<Ref> refs;
            try (var connection = db.getConnection()) {
                // pg_dump imports this snapshot while the read-only exporter remains open.
                connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                connection.setReadOnly(true);
                connection.setAutoCommit(false);
                try (var stmt = connection.createStatement(); var row = stmt.executeQuery("SELECT pg_export_snapshot()")) {
                    row.next();
                    String snapshot = row.getString(1);
                    refs = references(connection);
                    postgres(db, bin, "pg_dump", List.of("--format=custom", "--no-owner", "--no-privileges",
                            "--schema=docindex", "--schema=docindex_queue", "--snapshot=" + snapshot,
                            "--file=" + archive.resolve(DUMP)));
                }
                connection.commit();
            }
            for (Ref ref : refs) {
                validate(root, ref);
                copy(root, files, root.resolve("snapshots").resolve(ref.snapshot()));
                if (ref.artifact() != null) {
                    Path dir = root.resolve("artifacts").resolve(ref.artifact());
                    try (var list = Files.list(dir)) {
                        for (var file : list.toList()) copy(root, files, file);
                    }
                }
                validate(files, ref);
            }
            var manifest = new Manifest(1, hashes(archive));
            Files.write(archive.resolve(INDEX), JSON.writeValueAsBytes(manifest), StandardOpenOption.CREATE_NEW);
            return new Report("BACKUP", refs.size(), manifest.hashes().size());
        }
    }

    public static Report restore(PGSimpleDataSource db, Path data, Path source, Path bin)
            throws SQLException, IOException, InterruptedException {
        Path archive = source.toRealPath();
        Path target = data.toAbsolutePath().normalize();
        if (target.startsWith(archive) || Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Restore needs a new data directory outside the backup");
        }
        try (var lease = PostgresMaintenance.lease(db, null, false)) {
            if (lease == null) throw new IOException("Maintenance already running");
            try (var stmt = lease.connection().createStatement(); var row = stmt.executeQuery("""
                    SELECT to_regnamespace('docindex') IS NULL AND to_regnamespace('docindex_queue') IS NULL
                        AND EXISTS (SELECT FROM pg_extension WHERE extname='vector' AND extversion='0.8.7')
                    """)) {
                row.next();
                if (!row.getBoolean(1)) throw new IOException("Use a fresh database with pgvector 0.8.7 installed");
            }
            var manifest = JSON.readValue(archive.resolve(INDEX).toFile(), Manifest.class);
            if (manifest.version() != 1 || !hashes(archive).equals(manifest.hashes())) {
                throw new IOException("Backup integrity check failed");
            }
            Path staged = Files.createDirectory(target).toRealPath();
            Path files = archive.resolve("data");
            try (var paths = Files.walk(files)) {
                for (var path : paths.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                    copy(files, staged, path);
                    String relative = portable(archive.relativize(path));
                    if (!hash(staged.resolve(files.relativize(path))).equals(manifest.hashes().get(relative))) {
                        throw new IOException("Restored file digest mismatch");
                    }
                }
            }
            postgres(db, bin, "pg_restore", List.of("--exit-on-error", "--single-transaction", "--no-owner",
                    "--no-privileges", archive.resolve(DUMP).toString()));
            var refs = references(lease.connection());
            for (var ref : refs) validate(staged, ref);
            return new Report("RESTORE", refs.size(), manifest.hashes().size());
        }
    }

    private static List<Ref> references(Connection connection) throws SQLException, IOException {
        var refs = new ArrayList<Ref>();
        try (var stmt = connection.prepareStatement("""
                SELECT c.namespace,c.name,a.source_id,a.generation,a.snapshot_ref,a.input_name,a.input_bytes,
                    a.input_hash,a.artifact_ref,a.manifest_hash,a.quality_hash,a.gc_started_at
                FROM docindex.di_artifact a JOIN docindex.di_collection c ON c.id=a.collection_id
                WHERE a.purged_at IS NULL
                """); var row = stmt.executeQuery()) {
            while (row.next()) {
                if (row.getTimestamp(12) != null) throw new IOException("Finish interrupted GC before backup");
                refs.add(new Ref(new Scope(row.getString(1), row.getString(2), row.getString(3), row.getLong(4)),
                        row.getString(5), row.getString(6), row.getLong(7), row.getString(8),
                        row.getString(9), row.getString(10), row.getString(11)));
            }
        }
        return refs;
    }

    private static void postgres(PGSimpleDataSource db, Path bin, String tool, List<String> arguments)
            throws IOException, InterruptedException {
        if (db.getServerNames().length != 1 || !db.getDatabaseName().matches("[a-zA-Z0-9_-]+")) {
            throw new IOException("Backup requires a single PostgreSQL host and simple database name");
        }
        String executable = tool + (java.io.File.separatorChar == '\\' ? ".exe" : "");
        int port = db.getPortNumbers()[0];
        var command = new ArrayList<>(List.of(bin.resolve(executable).toString(), "--no-password",
                "--host=" + db.getServerNames()[0], "--port=" + (port == 0 ? 5432 : port),
                "--username=" + db.getUser(), "--dbname=" + db.getDatabaseName()));
        command.addAll(arguments);
        var builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.environment().put("PGPASSWORD", db.getPassword());
        var process = builder.start();
        try {
            if (!process.waitFor(30, TimeUnit.MINUTES) || process.exitValue() != 0) {
                throw new IOException(tool + " failed or timed out");
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}

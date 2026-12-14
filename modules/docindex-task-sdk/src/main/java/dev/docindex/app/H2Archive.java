package dev.docindex.app;

import dev.docindex.app.jdbc.*;


import com.fasterxml.jackson.databind.ObjectMapper;
import dev.docindex.api.DocumentChunk.Scope;
import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.*;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.*;
import java.util.zip.ZipFile;
import static dev.docindex.app.ArchiveFiles.*;

/** Trusted, whole-database backups for a dedicated local H2 file store. */
public final class H2Archive {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int VERSION = 2;

    public static Report backup(DataSource db, Path data, Path destination) throws SQLException, IOException {
        Path root = Files.createDirectories(data).toRealPath();
        Path requested = destination.toAbsolutePath().normalize();
        if (requested.getParent() == null) throw new IOException("Expected a new backup directory");
        // Windows may give the temporary parent an 8.3 alias. Canonicalize the
        // existing parent before deriving any child paths or checking containment.
        Path archive = requested.getParent().toRealPath().resolve(requested.getFileName());
        if (archive.startsWith(root) || archive.getParent().toRealPath().startsWith(root))
            throw new IOException("backup must be outside managed data");
        try (var guard = JdbcScan.lock(root.resolve("maintenance.lock")); var c = db.getConnection();
             var stmt = c.createStatement()) {
            if (!"H2".equals(c.getMetaData().getDatabaseProductName())) throw new SQLException("H2 required");
            stmt.execute("SET EXCLUSIVE 1");
            try {
                var refs = references(c);
                Files.createDirectory(archive);
                var files = Files.createDirectory(archive.resolve("data"));
                try (var backup = c.prepareStatement("BACKUP TO ?")) {
                    backup.setString(1, archive.resolve(DUMP).toString());
                    backup.execute();
                }
                for (var ref : refs) {
                    validate(root, ref);
                    copy(root, files, root.resolve("snapshots").resolve(ref.snapshot()));
                    if (ref.artifact() != null) {
                        try (var stream = Files.list(root.resolve("artifacts").resolve(ref.artifact()))) {
                            for (var file : stream.toList()) copy(root, files, file);
                        }
                    }
                    validate(files, ref);
                }
                var manifest = new Manifest(VERSION, hashes(archive));
                Files.write(archive.resolve(INDEX), JSON.writeValueAsBytes(manifest), StandardOpenOption.CREATE_NEW);
                return new Report("BACKUP", refs.size(), manifest.hashes().size());
            } finally { stmt.execute("SET EXCLUSIVE 0"); }
        }
    }

    private static List<Ref> references(Connection c) throws SQLException, IOException {
        var refs = new ArrayList<Ref>();
        try (var s = c.createStatement(); var r = s.executeQuery("""
                SELECT j.*,k.ns,k.collection_name,o.source_id
                FROM jdi_job_v1 j LEFT JOIN jdi_catalog_v1 k ON k.scope_id=j.scope_id
                LEFT JOIN jdi_origin_v1 o ON o.scope_id=j.scope_id AND o.src=j.src AND o.last_generation>=j.generation
                WHERE j.input_ref IS NOT NULL
                """)) {
            while (r.next()) {
                if (r.getString("ns") == null || Set.of("RUNNING","PURGING").contains(r.getString("stage")))
                    throw new IOException("register collections and drain workers or GC first");
                var source = r.getString("artifact_source");
                if (source == null) source = r.getString("source_id");
                var scope = new Scope(r.getString("ns"), r.getString("collection_name"),
                        source == null ? r.getString("src") : source, r.getLong("generation"));
                refs.add(new Ref(scope, r.getString("input_ref"), r.getString("input_name"), r.getLong("input_size"),
                        r.getString("input_hash"), r.getString("artifact"), r.getString("manifest"), r.getString("quality")));
            }
        }
        return refs;
    }

    public static Report restore(DataSource db, Path data, Path source) throws SQLException, IOException {
        String url, user, password;
        try {
            if (!db.getClass().getName().equals("org.h2.jdbcx.JdbcDataSource")) throw new IOException("H2 datasource required");
            user = (String) db.getClass().getMethod("getUser").invoke(db);
            password = (String) db.getClass().getMethod("getPassword").invoke(db);
            url = (String) db.getClass().getMethod("getURL").invoke(db);
        } catch (ReflectiveOperationException e) { throw new IOException("missing H2 JDBC URL", e); }
        if (!url.startsWith("jdbc:h2:file:")) throw new IOException("local H2 file URL required");
        var file = Path.of(url.substring("jdbc:h2:file:".length()).split(";", 2)[0] + ".mv.db").normalize();
        var root = data.toAbsolutePath().normalize();
        var archive = source.toRealPath();
        if (!file.isAbsolute() || root.startsWith(archive) || file.startsWith(archive) ||
                file.startsWith(root) || Files.exists(root, LinkOption.NOFOLLOW_LINKS)
                || Files.exists(file, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("restore requires new, separate data and database paths");
        var manifest = JSON.readValue(archive.resolve(INDEX).toFile(), Manifest.class);
        if (manifest.version() != VERSION || !manifest.hashes().equals(hashes(archive)))
            throw new IOException("backup integrity check failed");
        var files = archive.resolve("data");
        Path staged = Files.createDirectory(root).toRealPath();
        try (var stream = Files.walk(files)) {
            for (var path : stream.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                copy(files, staged, path);
                if (!hash(staged.resolve(files.relativize(path))).equals(manifest.hashes().get(portable(archive.relativize(path)))))
                    throw new IOException("restored file digest mismatch");
            }
        }
        Files.createDirectories(file.getParent());
        var temp = Files.createTempFile(file.getParent(), "restore-", ".mv.db");
        try {
            try (var zip = new ZipFile(archive.resolve(DUMP).toFile())) {
                if (zip.size() != 1) throw new IOException("expected one database");
                var entry = zip.entries().nextElement();
                if (!entry.getName().endsWith(".mv.db")) throw new IOException("unexpected backup format");
                try (var in = zip.getInputStream(entry)) {
                    Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            String stem = temp.toString().substring(0, temp.toString().length() - ".mv.db".length());
            if (stem.contains(";")) throw new IOException("invalid restore path");
            List<Ref> refs;
            try (var c = DriverManager.getConnection("jdbc:h2:file:" + stem + ";IFEXISTS=TRUE", user, password);
                 var s = c.createStatement()) {
                // Never publish an old credential that was revoked after this snapshot.
                s.executeUpdate("UPDATE jdi_grant_v1 SET revoked_at=CURRENT_TIMESTAMP WHERE revoked_at IS NULL");
                refs = references(c);
            }
            for (var ref : refs) validate(staged, ref);
            Files.move(temp, file);
            return new Report("RESTORE", refs.size(), manifest.hashes().size());
        } finally { Files.deleteIfExists(temp); }
    }
}

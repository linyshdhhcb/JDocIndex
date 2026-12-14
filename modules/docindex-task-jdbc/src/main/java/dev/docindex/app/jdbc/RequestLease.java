package dev.docindex.app.jdbc;

import dev.docindex.rag.jdbc.JdbcRagKeys;
import java.sql.SQLException;

/** One shared collection reservation per public operation, including long uploads. */
public final class RequestLease implements AutoCloseable {
    private final JdbcRagKeys.Permit permit;
    private final Thread renewal;
    private static final ThreadLocal<RequestLease> CURRENT = new ThreadLocal<>();
    private final RequestLease parent = CURRENT.get();

    public static void beforeCommit(javax.sql.DataSource db, java.sql.Connection connection) throws SQLException {
        for (var lease = CURRENT.get(); lease != null; lease = lease.parent) {
            if (!lease.permit.belongsTo(db)) continue;
            if (lease.lost || Thread.currentThread().isInterrupted())
                throw new SQLException("Request cancelled", "57014");
            lease.permit.fence(connection);
        }
    }
    private boolean closed;
    private volatile boolean lost;

    public RequestLease(JdbcRagKeys.Permit permit) {
        this.permit = permit;
        var caller = Thread.currentThread();
        renewal = permit.leased() ? Thread.startVirtualThread(() -> renew(caller)) : null;
        CURRENT.set(this);
    }

    private void renew(Thread caller) {
        try {
            while (true) {
                Thread.sleep(30000);
                if (!permit.renew()) break;
            }
        } catch (InterruptedException done) {
            return;
        } catch (SQLException | RuntimeException unavailable) {
            // Lost ownership. Cancel in-flight work and reject any successful return.
        }
        synchronized (this) {
            if (!closed) {
                lost = true;
                caller.interrupt();
            }
        }
    }

    @Override public void close() throws SQLException {
        if (parent == null) CURRENT.remove();
        else CURRENT.set(parent);
        synchronized (this) { closed = true; }
        if (renewal != null) renewal.interrupt();
        permit.close();
        if (lost) throw new SQLException("Collection lease lost", "08006");
    }
}

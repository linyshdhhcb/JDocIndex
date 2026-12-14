package dev.docindex.app.jdbc;

import dev.docindex.rag.jdbc.JdbcRagKeys;
import java.sql.SQLException;

/** One shared collection reservation per public operation, including long uploads. */
public final class RequestLease implements AutoCloseable {
    private final JdbcRagKeys.Permit permit;
    private final Thread renewal;
    private boolean closed;
    private boolean lost;

    public RequestLease(JdbcRagKeys.Permit permit) {
        this.permit = permit;
        var caller = Thread.currentThread();
        renewal = permit.leased() ? Thread.startVirtualThread(() -> renew(caller)) : null;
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
        synchronized (this) { closed = true; }
        if (renewal != null) renewal.interrupt();
        permit.close();
        if (lost) throw new SQLException("Collection lease lost", "08006");
    }
}

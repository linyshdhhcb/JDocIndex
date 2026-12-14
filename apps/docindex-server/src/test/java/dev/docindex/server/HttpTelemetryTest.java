package dev.docindex.server;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HttpTelemetryTest {
    @Test void expiryInterruptsRunningWorkAndClosesTransport() throws Exception {
        var stopped = new java.util.concurrent.CountDownLatch(1);
        var disconnected = new java.util.concurrent.atomic.AtomicBoolean();
        var handler = Thread.startVirtualThread(() -> {
            try { Thread.sleep(30000); }
            catch (InterruptedException expected) { stopped.countDown(); }
        });
        try {
            IndexHttpServer.expiry(handler, () -> disconnected.set(true)).run();
            assertTrue(stopped.await(2, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(disconnected.get());
        } finally { handler.interrupt(); }
    }

    @Test void boundsLabelsAndSeparatesStatusClasses() {
        assertEquals("jobs", HttpTelemetry.operation("/v1/jobs/secret"));
        assertEquals("other", HttpTelemetry.operation("/private-token"));
        try (var metrics = new HttpTelemetry(null, null)) {
            var span = new HttpTelemetry.Span("search", System.nanoTime(), null, null, null, 0);
            metrics.end(span, 200);
            metrics.end(span, 201);
            metrics.end(span, 403);
            try (var sample = dev.docindex.core.parser.StageTimer.SEARCH.start()) { Thread.onSpinWait(); }
            String text = metrics.render();
            assertTrue(text.contains("jdocindex_stage_seconds_count{stage=\"SEARCH\"} 1"));
            assertTrue(text.contains("jdocindex_http_requests_total{operation=\"search\",status=\"2xx\"} 2\n"));
            assertTrue(text.contains("status=\"4xx\"} 1\n"));
        }
        assertThrows(IllegalArgumentException.class, () -> new HttpTelemetry("short", null));
        assertThrows(IllegalArgumentException.class, () -> new HttpTelemetry(null, "file:///tmp/output"));
    }
}

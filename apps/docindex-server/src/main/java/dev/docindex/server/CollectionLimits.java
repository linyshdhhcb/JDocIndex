package dev.docindex.server;

import java.util.HashMap;
import java.util.concurrent.TimeUnit;

/** One server namespace, keyed only by verified collection names. */
final class CollectionLimits {
    private static final long WINDOW = TimeUnit.MINUTES.toNanos(1);
    private final HashMap<String, Bucket> buckets = new HashMap<>();
    private final int concurrent;
    private final int requests;

    private static final class Bucket {
        long start;
        int active;
        int used;
        Bucket(long now) { start = now; }
    }

    CollectionLimits(int concurrent, int requests) {
        this.concurrent = concurrent;
        this.requests = requests;
    }

    synchronized boolean enter(String name, long now) {
        if (requests == 0 && concurrent == 0) return true;
        if (buckets.size() >= 4096 && !buckets.containsKey(name)) {
            buckets.values().removeIf(b -> b.active == 0 && now - b.start >= WINDOW);
            if (buckets.size() >= 4096) return false;
        }
        var b = buckets.computeIfAbsent(name, ignored -> new Bucket(now));
        if (now - b.start >= WINDOW) { b.start = now; b.used = 0; }
        if ((concurrent > 0 && b.active >= concurrent) || (requests > 0 && b.used >= requests)) return false;
        b.active++;
        b.used++;
        return true;
    }

    synchronized void leave(String name) {
        if (requests == 0 && concurrent == 0) return;
        if (--buckets.get(name).active == 0 && requests == 0) buckets.remove(name);
    }
}

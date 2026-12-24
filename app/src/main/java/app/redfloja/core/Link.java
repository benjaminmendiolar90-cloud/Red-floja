package app.redfloja.core;

import java.util.ArrayDeque;
import java.util.Random;

/** Un sentido de la conexión (subida o bajada): decide qué paquete se pierde y cuándo sale cada uno. */
final class Link {
    private static final long MS = 1_000_000L;
    /** Si la cola supera este tiempo, se descarta, como hace un router saturado. */
    private static final long MAX_BACKLOG = 2000 * MS;

    private static final class Item {
        final byte[] data;
        final long at;
        Item(byte[] data, long at) { this.data = data; this.at = at; }
    }

    private final boolean uplink;
    private final Random random = new Random();
    private final ArrayDeque<Item> queue = new ArrayDeque<>();
    private long lineFreeAt;
    private long lastRelease;
    long dropped;

    Link(boolean uplink) { this.uplink = uplink; }

    void offer(byte[] packet, long now, Profile p) {
        if (inOutage(now, p) || (p.lossPct > 0 && random.nextInt(100) < p.lossPct)) {
            dropped++;
            return;
        }
        long at = now;
        int kbps = uplink ? p.upKbps : p.downKbps;
        if (kbps > 0) {
            long start = Math.max(now, lineFreeAt);
            if (start - now > MAX_BACKLOG) {
                dropped++;
                return;
            }
            // bits / (kbit/s) = ms
            lineFreeAt = start + packet.length * 8L * MS / kbps;
            at = lineFreeAt;
        } else {
            lineFreeAt = now;
        }
        at += p.delayMs * MS / 2;
        if (p.jitterMs > 0) at += (long) (random.nextDouble() * p.jitterMs * MS / 2);
        // Se respeta el orden de llegada.
        at = Math.max(at, lastRelease);
        lastRelease = at;
        queue.add(new Item(packet, at));
    }

    private static boolean inOutage(long now, Profile p) {
        if (p.outageEverySec <= 0 || p.outageForSec <= 0) return false;
        long period = p.outageEverySec * 1000L * MS;
        return Math.floorMod(now, period) >= period - Math.min(period, p.outageForSec * 1000L * MS);
    }

    byte[] poll(long now) {
        Item it = queue.peek();
        if (it == null || it.at > now) return null;
        queue.poll();
        return it.data;
    }

    long nextAt() {
        Item it = queue.peek();
        return it == null ? Long.MAX_VALUE : it.at;
    }
}

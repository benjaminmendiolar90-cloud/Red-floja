package app.redfloja.core;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.StandardProtocolFamily;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * El motor: recibe los paquetes de las apps elegidas, les aplica las condiciones de red
 * y los reenvía a su destino original.
 *
 * PRIVACIDAD: este archivo y TcpConn son los únicos que abren conexiones. El destino sale siempre
 * de target(), que devuelve la misma dirección que pidió la app. El contenido no se guarda
 * ni se copia a ningún otro lado.
 */
public class Engine implements Runnable {
    private static final long MS = 1_000_000L, SEC = 1000 * MS;
    private static final int MAX_CONNECTIONS = 1024, MAX_INBOX = 4096;

    /** Avisos para mostrar en pantalla. Se llaman desde el hilo del motor. */
    public interface Listener {
        void onDestination(String protocol, String ip, int port);
    }

    private static final class Udp {
        final DatagramChannel channel;
        final int appIp, appPort;
        final java.util.HashSet<Long> seen = new java.util.HashSet<>();
        long lastActivity;
        Udp(DatagramChannel c, int ip, int port) { channel = c; appIp = ip; appPort = port; }
    }

    private final Tun tun;
    private final Listener listener;
    final Selector selector;
    final SecureRandom random = new SecureRandom();
    final ByteBuffer scratch = ByteBuffer.allocate(65536);
    private final long start = System.nanoTime();

    private final ConcurrentLinkedQueue<byte[]> inbox = new ConcurrentLinkedQueue<>();
    private final AtomicInteger inboxSize = new AtomicInteger();
    private final Link up = new Link(true), down = new Link(false);
    private final HashMap<Long, TcpConn> tcp = new HashMap<>();
    private final HashMap<Integer, Udp> udp = new HashMap<>();
    private long nextTimer = Long.MAX_VALUE, nextSweep;

    private volatile Profile profile;
    private volatile boolean running = true;
    int packetsDown;
    volatile long bytesUp, bytesDown;
    private volatile long droppedTotal;
    private volatile int active;

    public Engine(Tun tun, Profile profile, Listener listener) throws IOException {
        this.tun = tun;
        this.profile = profile;
        this.listener = listener;
        this.selector = Selector.open();
    }

    // ---- Puntos que completa Android (o las pruebas) ----

    /** Marca el socket para que salga por la red real y no vuelva a entrar en la VPN. */
    protected boolean protect(Socket s) { return true; }
    protected boolean protect(DatagramSocket s) { return true; }

    /** A dónde conectarse: exactamente a donde pidió la app. */
    protected InetSocketAddress target(int ip, int port) throws IOException {
        return new InetSocketAddress(InetAddress.getByAddress(Ip.bytes(ip)), port);
    }

    /** Dirección de quien respondió. */
    protected int origin(InetSocketAddress from) {
        byte[] a = from.getAddress().getAddress();
        return a.length == 4 ? Ip.i32(a, 0) : 0;
    }

    // ---- Control ----

    public void setProfile(Profile p) { profile = p; selector.wakeup(); }
    public void stop() { running = false; selector.wakeup(); }
    public long bytesUp() { return bytesUp; }
    public long bytesDown() { return bytesDown; }
    public long dropped() { return droppedTotal; }
    public int activeConnections() { return active; }

    long now() { return System.nanoTime() - start; }

    /** Lee del túnel hasta que se cierre. Va en su propio hilo. */
    public void readLoop() {
        byte[] buf = new byte[65536];
        try {
            while (running) {
                int n = tun.read(buf);
                if (n < 0) break;
                if (n == 0 || inboxSize.get() > MAX_INBOX) continue;
                byte[] p = new byte[n];
                System.arraycopy(buf, 0, p, 0, n);
                inbox.add(p);
                inboxSize.incrementAndGet();
                selector.wakeup();
            }
        } catch (IOException e) {
            // El túnel se cerró.
        }
        stop();
    }

    @Override public void run() {
        try {
            while (running) step();
        } catch (IOException e) {
            // El túnel se cerró.
        } finally {
            running = false;
            for (TcpConn c : new ArrayList<>(tcp.values())) c.close(true);
            for (Udp u : udp.values()) closeQuietly(u.channel);
            udp.clear();
            closeQuietly(selector);
        }
    }

    private void step() throws IOException {
        long now = now();
        byte[] p;
        while ((p = inbox.poll()) != null) {
            inboxSize.decrementAndGet();
            if (Ip.valid(p)) up.offer(p, now, profile);
        }
        while ((p = up.poll(now)) != null) handle(p, now);
        if (now >= nextTimer) timers(now);
        if (now >= nextSweep) sweep(now);
        now = now();
        while ((p = down.poll(now)) != null) tun.write(p);
        droppedTotal = up.dropped + down.dropped;
        active = tcp.size() + udp.size();

        long next = Math.min(Math.min(up.nextAt(), down.nextAt()), Math.min(nextTimer, nextSweep));
        long wait = next - now();
        if (!inbox.isEmpty() || wait <= 0) selector.selectNow();
        else selector.select((wait + MS - 1) / MS);

        now = now();
        for (Iterator<SelectionKey> it = selector.selectedKeys().iterator(); it.hasNext(); ) {
            SelectionKey k = it.next();
            it.remove();
            if (!k.isValid()) continue;
            Object a = k.attachment();
            if (a instanceof TcpConn) ((TcpConn) a).onReady(now);
            else readUdp((Udp) a, now);
        }
    }

    private void handle(byte[] p, long now) {
        int ihl = (Ip.u8(p, 0) & 15) * 4, total = Ip.u16(p, 2);
        int dst = Ip.i32(p, 16);
        if (Ip.u8(p, 9) == Ip.UDP) handleUdp(p, ihl, dst, now);
        else handleTcp(p, ihl, total, dst, now);
    }

    // ---- TCP ----

    private void handleTcp(byte[] p, int ihl, int total, int dst, long now) {
        int sport = Ip.u16(p, ihl), dport = Ip.u16(p, ihl + 2);
        int flags = Ip.u8(p, ihl + 13);
        long key = (dst & 0xffffffffL) << 32 | (long) dport << 16 | sport;
        TcpConn c = tcp.get(key);
        if (c != null && c.lingering() && (flags & (Ip.SYN | Ip.ACK)) == Ip.SYN) {
            c.close(false); // el teléfono reutilizó el mismo puerto
            c = null;
        }
        if (c != null) {
            c.onPacket(p, ihl, total, now);
            return;
        }
        if ((flags & Ip.RST) != 0) return;
        if ((flags & (Ip.SYN | Ip.ACK)) != Ip.SYN) {
            // Paquete de una conexión que no existe: responder que está cerrada.
            int off = ihl + (Ip.u8(p, ihl + 12) >> 4) * 4;
            boolean hasAck = (flags & Ip.ACK) != 0;
            int seq = hasAck ? Ip.i32(p, ihl + 8) : 0;
            int ack = Ip.i32(p, ihl + 4) + total - off + ((flags & Ip.FIN) != 0 ? 1 : 0);
            toApp(Ip.tcp(dst, dport, Ip.i32(p, 12), sport, seq, ack, Ip.RST | Ip.ACK, 0, new byte[0], null, 0, 0));
            return;
        }
        if (tcp.size() >= MAX_CONNECTIONS) return;
        c = new TcpConn(this, key, p, ihl, now);
        tcp.put(key, c);
        listener.onDestination("TCP", Ip.text(dst), dport);
        c.connect();
    }

    void toApp(byte[] packet) {
        packetsDown++;
        down.offer(packet, now(), profile);
    }

    void forget(TcpConn c) { tcp.remove(c.key, c); }

    void wantTimer(long at) { nextTimer = Math.min(nextTimer, at); }

    private void timers(long now) {
        nextTimer = Long.MAX_VALUE;
        for (TcpConn c : new ArrayList<>(tcp.values())) {
            if (c.timerAt != 0 && c.timerAt <= now) c.onTimer(now);
            if (c.timerAt != 0) wantTimer(c.timerAt);
        }
    }

    // ---- UDP ----

    private void handleUdp(byte[] p, int ihl, int dst, long now) {
        if (dst >>> 28 >= 14) return; // multicast y difusión
        int sport = Ip.u16(p, ihl), dport = Ip.u16(p, ihl + 2), len = Ip.u16(p, ihl + 4) - 8;
        Udp u = udp.get(sport);
        try {
            if (u == null) {
                if (udp.size() >= MAX_CONNECTIONS) return;
                DatagramChannel ch = DatagramChannel.open(StandardProtocolFamily.INET);
                ch.configureBlocking(false);
                if (!protect(ch.socket())) { ch.close(); return; }
                ch.bind(null);
                u = new Udp(ch, Ip.i32(p, 12), sport);
                ch.register(selector, SelectionKey.OP_READ, u);
                udp.put(sport, u);
            }
            u.lastActivity = now;
            if (u.seen.size() < 256 && u.seen.add((long) dst << 16 | dport)) {
                listener.onDestination("UDP", Ip.text(dst), dport);
            }
            u.channel.send(ByteBuffer.wrap(p, ihl + 8, len), target(dst, dport));
            bytesUp += len;
        } catch (IOException | RuntimeException e) {
            // En UDP un envío fallido equivale a un paquete perdido.
        }
    }

    private void readUdp(Udp u, long now) {
        try {
            for (int i = 0; i < 64; i++) {
                scratch.clear();
                InetSocketAddress from = (InetSocketAddress) u.channel.receive(scratch);
                if (from == null) return;
                int n = scratch.position(), src = origin(from);
                if (src == 0 || n > 65507) continue;
                u.lastActivity = now;
                bytesDown += n;
                toApp(Ip.udp(src, from.getPort(), u.appIp, u.appPort, scratch.array(), n));
            }
        } catch (IOException | RuntimeException e) {
            // Destino inaccesible: se ignora y la sesión vence sola.
        }
    }

    private void sweep(long now) {
        nextSweep = now + 15 * SEC;
        for (Iterator<Udp> it = udp.values().iterator(); it.hasNext(); ) {
            Udp u = it.next();
            if (now - u.lastActivity > 120 * SEC) {
                closeQuietly(u.channel);
                it.remove();
            }
        }
        for (TcpConn c : new ArrayList<>(tcp.values())) {
            if (now - c.lastActivity > 3600 * SEC) c.abort();
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        try { c.close(); } catch (IOException ignored) { }
    }
}

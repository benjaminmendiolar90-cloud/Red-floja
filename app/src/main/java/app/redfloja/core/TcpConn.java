package app.redfloja.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;

/**
 * Una conexión TCP de una app. De un lado habla TCP con el teléfono (paquetes),
 * del otro usa un socket común hacia el destino que la app pidió.
 */
final class TcpConn {
    private static final long MS = 1_000_000L;
    private static final int SND_CAP = 256 * 1024, RCV_CAP = 256 * 1024, RCV_SCALE = 3;
    private static final int CONNECTING = 0, SYN_SENT = 1, OPEN = 2, LINGER = 3, DEAD = 4;
    private static final byte[] NO_OPTIONS = new byte[0];

    private final Engine engine;
    final long key;
    private final int appIp, appPort, dstIp, dstPort;
    private SocketChannel channel;
    private SelectionKey sk;
    private int state = CONNECTING;
    long lastActivity;

    // App -> destino
    private int rcvNxt, rcvEdge;
    private boolean appFin, upstreamShut;
    private final ArrayDeque<ByteBuffer> toUpstream = new ArrayDeque<>();
    private int toUpstreamBytes;
    private final ArrayList<Seg> outOfOrder = new ArrayList<>();
    private int outOfOrderBytes;

    // Destino -> app
    private final Ring send = new Ring(SND_CAP);
    private int base;      // número de secuencia del primer byte de "send"
    private int sndUna, sndNxt;
    private int sndWnd, sndScale, mss = 536;
    private boolean scaling, sackOk, upstreamEof, finSent, finAcked;
    private final ArrayDeque<Sent> sent = new ArrayDeque<>();
    private long order;    // cuenta cada envío, para saber cuál salió antes
    private int inFlight;  // bytes enviados que se suponen todavía en viaje
    private int cwnd, ssthresh = Integer.MAX_VALUE, dupAcks, recover;
    private boolean recovering;
    private long rtoNs = 1000 * MS, srtt, rttvar, synAt;
    private int retries;
    /** Próximo vencimiento del temporizador; 0 = apagado. */
    long timerAt;

    private static final class Seg {
        final int seq;
        final byte[] data;
        Seg(int seq, byte[] data) { this.seq = seq; this.data = data; }
    }

    /** Un segmento enviado a la app que todavía no confirmó. */
    private static final class Sent {
        int seq, len, tries;
        boolean fin, sacked, lost;
        long order, at;
        int end() { return seq + len + (fin ? 1 : 0); }
    }

    TcpConn(Engine engine, long key, byte[] syn, int ihl, long now) {
        this.engine = engine;
        this.key = key;
        appIp = Ip.i32(syn, 12);
        dstIp = Ip.i32(syn, 16);
        appPort = Ip.u16(syn, ihl);
        dstPort = Ip.u16(syn, ihl + 2);
        rcvNxt = Ip.i32(syn, ihl + 4) + 1;
        rcvEdge = rcvNxt;
        sndWnd = Ip.u16(syn, ihl + 14);
        int iss = engine.random.nextInt();
        sndUna = iss;
        sndNxt = base = iss + 1;
        lastActivity = now;
        parseOptions(syn, ihl + 20, ihl + (Ip.u8(syn, ihl + 12) >> 4) * 4);
        cwnd = 10 * mss;
    }

    private void parseOptions(byte[] p, int i, int end) {
        while (i < end) {
            int kind = Ip.u8(p, i);
            if (kind == 0) return;
            if (kind == 1) { i++; continue; }
            if (i + 1 >= end) return;
            int len = Ip.u8(p, i + 1);
            if (len < 2 || i + len > end) return;
            if (kind == 2 && len == 4) mss = Math.max(256, Math.min(1460, Ip.u16(p, i + 2)));
            if (kind == 4 && len == 2) sackOk = true;
            if (kind == 3 && len == 3) { scaling = true; sndScale = Math.min(14, Ip.u8(p, i + 2)); }
            i += len;
        }
    }

    boolean lingering() { return state == LINGER; }

    void connect() {
        try {
            channel = SocketChannel.open();
            channel.configureBlocking(false);
            channel.socket().setTcpNoDelay(true);
            if (!engine.protect(channel.socket())) throw new IOException("protect");
            sk = channel.register(engine.selector, SelectionKey.OP_CONNECT, this);
            if (channel.connect(engine.target(dstIp, dstPort))) connected(engine.now());
        } catch (IOException | RuntimeException e) {
            abort();
        }
    }

    private void connected(long now) {
        state = SYN_SENT;
        sendSynAck();
        synAt = now;
        arm(now);
        updateInterest();
    }

    /** El socket hacia el destino tiene novedades. */
    void onReady(long now) {
        try {
            if (state == CONNECTING) {
                if (sk.isConnectable() && channel.finishConnect()) connected(now);
                return;
            }
            if (state == DEAD || state == LINGER) return;
            if (sk.isWritable()) flushUpstream();
            if (sk.isReadable()) readUpstream();
            if (state == OPEN) output(now);
            lastActivity = now;
            finishIfDone(now);
            if (state == OPEN || state == SYN_SENT) updateInterest();
        } catch (IOException | RuntimeException e) {
            abort();
        }
    }

    private void readUpstream() throws IOException {
        while (!upstreamEof && send.free() > 0) {
            ByteBuffer b = engine.scratch;
            b.clear();
            b.limit(Math.min(b.capacity(), send.free()));
            int n = channel.read(b);
            if (n < 0) upstreamEof = true;
            if (n <= 0) return;
            send.add(b.array(), 0, n);
        }
    }

    private void flushUpstream() throws IOException {
        int before = window();
        while (!toUpstream.isEmpty()) {
            ByteBuffer b = toUpstream.peek();
            toUpstreamBytes -= channel.write(b);
            if (b.hasRemaining()) break;
            toUpstream.poll();
        }
        if (toUpstream.isEmpty() && appFin && !upstreamShut) {
            upstreamShut = true;
            channel.shutdownOutput();
        }
        // Se había frenado a la app por falta de lugar: avisar que ya puede seguir.
        if (before < 2 * mss && window() >= 2 * mss && !appFin) ack();
    }

    private void updateInterest() {
        if (sk == null || !sk.isValid()) return;
        int ops = 0;
        if (!upstreamEof && send.free() > 0) ops |= SelectionKey.OP_READ;
        if (!toUpstream.isEmpty()) ops |= SelectionKey.OP_WRITE;
        sk.interestOps(ops);
    }

    // ---- Paquetes de la app ----

    void onPacket(byte[] p, int ihl, int total, long now) {
        int flags = Ip.u8(p, ihl + 13);
        int seq = Ip.i32(p, ihl + 4), ackNo = Ip.i32(p, ihl + 8);
        int wnd = Ip.u16(p, ihl + 14);
        int off = ihl + (Ip.u8(p, ihl + 12) >> 4) * 4;
        int len = total - off;
        lastActivity = now;

        if ((flags & Ip.RST) != 0) {
            if (state == CONNECTING || (seq - rcvNxt >= 0 && seq - rcvEdge <= 0) || seq == rcvNxt) close(true);
            return;
        }
        if ((flags & Ip.SYN) != 0) {
            if (state == SYN_SENT) sendSynAck();
            return;
        }
        if (state == CONNECTING || (flags & Ip.ACK) == 0) return;
        if (state == LINGER) {
            if (len > 0 || (flags & Ip.FIN) != 0) ack();
            return;
        }
        try {
            if (!onAck(p, ihl, off, ackNo, wnd << (scaling ? sndScale : 0), len, flags, now)) return;
            boolean mustAck = false;
            if (len > 0) {
                accept(seq, p, off, len);
                mustAck = true;
            } else if ((flags & Ip.FIN) == 0 && seq != rcvNxt) {
                mustAck = true; // keepalive o sonda de ventana
            }
            if ((flags & Ip.FIN) != 0) {
                if (!appFin && seq + len == rcvNxt) {
                    appFin = true;
                    rcvNxt++;
                }
                mustAck = true;
            }
            if (!toUpstream.isEmpty() || (appFin && !upstreamShut)) flushUpstream();
            int sent = engine.packetsDown;
            output(now);
            if (mustAck && engine.packetsDown == sent) ack();
            finishIfDone(now);
            if (state == OPEN) updateInterest();
        } catch (IOException | RuntimeException e) {
            abort();
        }
    }

    private boolean onAck(byte[] p, int ihl, int optEnd, int ackNo, int wnd, int len, int flags, long now) {
        if (state == SYN_SENT) {
            if (ackNo != sndNxt) {
                if (ackNo - sndNxt > 0) abort();
                return false;
            }
            state = OPEN;
            sndUna = ackNo;
            sndWnd = wnd;
            if (retries == 0) sampleRtt(now - synAt);
            retries = 0;
            timerAt = 0;
            return true;
        }
        int acked = ackNo - sndUna;
        if (acked < 0) return true;             // confirmación vieja
        if (ackNo - sndNxt > 0) { ack(); return false; }

        long newest = 0, rtt = -1;
        for (Sent s; (s = sent.peek()) != null && s.end() - ackNo <= 0; ) {
            sent.poll();
            if (!s.sacked && !s.lost) inFlight -= s.len;
            if (!s.sacked) newest = Math.max(newest, s.order);
            if (s.tries == 1 && !s.sacked) rtt = now - s.at;
            if (s.fin) finAcked = true;
        }
        if (acked > 0) {
            int data = Math.min(ackNo - base, send.size());
            send.drop(data);
            base += data;
            sndUna = ackNo;
            Sent s = sent.peek();
            if (s != null && s.seq - ackNo < 0) {
                int part = ackNo - s.seq;
                if (!s.sacked && !s.lost) inFlight -= part;
                s.seq += part;
                s.len -= part;
            }
        }
        if (sackOk && !sent.isEmpty()) newest = Math.max(newest, readSack(p, ihl + 20, optEnd));

        // La simulación nunca desordena paquetes: si llegó uno enviado después, los anteriores se perdieron.
        boolean loss = false;
        if (newest > 0) for (Sent s : sent) {
            if (!s.sacked && !s.lost && s.order < newest) { markLost(s); loss = true; }
        }
        if (!sackOk && !sent.isEmpty()) {
            boolean dup = acked == 0 && len == 0 && (flags & Ip.FIN) == 0 && wnd == sndWnd;
            dupAcks = dup ? dupAcks + 1 : 0;
            Sent s = sent.peek();
            if (!s.lost && (dupAcks == 3 || (acked > 0 && recovering && ackNo - recover < 0))) {
                markLost(s);
                loss = true;
            }
        }

        if (recovering && ackNo - recover >= 0) recovering = false;
        if (loss && !recovering) {
            recovering = true;
            recover = sndNxt;
            ssthresh = Math.max(cwnd * 7 / 10, 10 * mss);
            cwnd = Math.min(cwnd, ssthresh);
        } else if (acked > 0 && !recovering) {
            cwnd += cwnd < ssthresh ? acked : Math.max(1, (int) ((long) mss * acked / cwnd));
            cwnd = Math.min(cwnd, 4 * SND_CAP);
        }
        if (rtt >= 0) sampleRtt(rtt);
        if (acked > 0 || newest > 0) {
            retries = 0;
            timerAt = 0;
        }
        if (sndWnd == 0 && wnd > 0) { retries = 0; timerAt = 0; }
        sndWnd = wnd;
        return true;
    }

    private void markLost(Sent s) {
        s.lost = true;
        inFlight -= s.len;
    }

    /** Marca lo que la app ya recibió salteado. Devuelve el envío más nuevo que llegó. */
    private long readSack(byte[] p, int i, int end) {
        long newest = 0;
        while (i < end) {
            int kind = Ip.u8(p, i);
            if (kind == 0) break;
            if (kind == 1) { i++; continue; }
            if (i + 1 >= end) break;
            int len = Ip.u8(p, i + 1);
            if (len < 2 || i + len > end) break;
            if (kind == 5) for (int k = i + 2; k + 8 <= i + len; k += 8) {
                int from = Ip.i32(p, k), to = Ip.i32(p, k + 4);
                for (Sent s : sent) {
                    if (s.sacked || s.seq - from < 0 || s.end() - to > 0) continue;
                    if (!s.lost) inFlight -= s.len;
                    s.sacked = true;
                    s.lost = false;
                    newest = Math.max(newest, s.order);
                }
            }
            i += len;
        }
        return newest;
    }

    private void accept(int seq, byte[] p, int off, int len) {
        if (appFin) return;
        int skip = rcvNxt - seq;
        if (skip < 0) {
            // Llegó adelantado: se guarda hasta que aparezca lo que falta.
            if (-skip + len <= rcvEdge - rcvNxt && outOfOrderBytes + len <= RCV_CAP) {
                for (Seg s : outOfOrder) if (s.seq == seq && s.data.length >= len) return;
                byte[] d = new byte[len];
                System.arraycopy(p, off, d, 0, len);
                outOfOrder.add(new Seg(seq, d));
                outOfOrderBytes += len;
            }
            return;
        }
        if (skip >= len) return;
        int n = Math.min(len - skip, rcvEdge - rcvNxt);
        if (n <= 0) return;
        queueUpstream(p, off + skip, n);
        boolean progress = !outOfOrder.isEmpty();
        while (progress) {
            progress = false;
            for (int i = 0; i < outOfOrder.size(); i++) {
                Seg s = outOfOrder.get(i);
                int sk = rcvNxt - s.seq;
                if (sk < 0) continue;
                outOfOrder.remove(i--);
                outOfOrderBytes -= s.data.length;
                if (sk < s.data.length) {
                    queueUpstream(s.data, sk, s.data.length - sk);
                    progress = true;
                }
            }
        }
    }

    private void queueUpstream(byte[] src, int off, int len) {
        byte[] d = new byte[len];
        System.arraycopy(src, off, d, 0, len);
        toUpstream.add(ByteBuffer.wrap(d));
        toUpstreamBytes += len;
        rcvNxt += len;
        engine.bytesUp += len;
    }

    // ---- Paquetes hacia la app ----

    private void output(long now) {
        if (state != OPEN) return;
        for (Sent s : sent) {
            if (inFlight >= cwnd) break;
            if (s.lost) transmit(s, now);
        }
        while (!finSent) {
            int unsent = send.size() - (sndNxt - base);
            int room = Math.min(sndWnd - (sndNxt - sndUna), cwnd - inFlight);
            int n = Math.min(Math.min(mss, unsent), room);
            if (n <= 0 || (n < mss && n < unsent && !sent.isEmpty())) break;
            Sent s = new Sent();
            s.seq = sndNxt;
            s.len = n;
            sndNxt += n;
            sent.add(s);
            transmit(s, now);
            engine.bytesDown += n;
        }
        if (upstreamEof && !finSent && sndNxt - base == send.size()) {
            Sent s = new Sent();
            s.seq = sndNxt++;
            s.fin = finSent = true;
            sent.add(s);
            transmit(s, now);
        }
        if (timerAt == 0 && (!sent.isEmpty() || send.size() > 0)) arm(now);
    }

    private void transmit(Sent s, long now) {
        s.order = ++order;
        s.at = now;
        s.tries++;
        s.lost = false;
        inFlight += s.len;
        segment(s.seq, Ip.ACK | (s.fin ? Ip.FIN : Ip.PSH), NO_OPTIONS, s.seq - base, s.len);
    }

    private void sampleRtt(long r) {
        if (srtt == 0) {
            srtt = r;
            rttvar = r / 2;
        } else {
            rttvar = (3 * rttvar + Math.abs(srtt - r)) / 4;
            srtt = (7 * srtt + r) / 8;
        }
        rtoNs = Math.max(200 * MS, Math.min(60000 * MS, srtt + 4 * rttvar));
    }

    private void arm(long now) {
        timerAt = now + Math.min(60000 * MS, rtoNs << Math.min(retries, 6));
        engine.wantTimer(timerAt);
    }

    void onTimer(long now) {
        if (state == LINGER) { close(false); return; }
        timerAt = 0;
        retries++;
        if (state == SYN_SENT) {
            if (retries > 6) { close(true); return; }
            sendSynAck();
            arm(now);
            return;
        }
        if (state != OPEN) return;
        if (sent.isEmpty()) {
            // Ventana cerrada: preguntar si ya hay lugar.
            if (sndWnd == 0) segment(sndUna - 1, Ip.ACK, NO_OPTIONS, 0, 0);
            else output(now);
            arm(now);
            return;
        }
        if (retries > 12) { abort(); return; }
        for (Sent s : sent) if (!s.sacked && !s.lost) markLost(s);
        ssthresh = Math.max(cwnd / 2, 10 * mss);
        cwnd = 2 * mss;
        recovering = false;
        dupAcks = 0;
        output(now);
    }

    private int window() {
        int w = Math.max(0, RCV_CAP - toUpstreamBytes);
        return scaling ? w : Math.min(w, 65535);
    }

    private void segment(int seq, int flags, byte[] options, int dataOff, int len) {
        int w = window();
        // Nunca achicar lo que ya se ofreció.
        if (rcvNxt + w - rcvEdge < 0) w = rcvEdge - rcvNxt;
        int field;
        if ((flags & Ip.SYN) != 0 || !scaling) {
            field = Math.min(w, 65535);
            w = field;
        } else {
            field = Math.min(w >> RCV_SCALE, 65535);
            w = field << RCV_SCALE;
        }
        if (rcvNxt + w - rcvEdge > 0) rcvEdge = rcvNxt + w;
        engine.toApp(Ip.tcp(dstIp, dstPort, appIp, appPort, seq, rcvNxt, flags, field, options, send, dataOff, len));
    }

    private void sendSynAck() {
        byte[] o = new byte[12];
        Arrays.fill(o, (byte) 1); // relleno
        o[0] = 2; o[1] = 4; Ip.put16(o, 2, 1460);
        if (scaling) { o[5] = 3; o[6] = 3; o[7] = RCV_SCALE; }
        if (sackOk) { o[10] = 4; o[11] = 2; }
        segment(sndUna, Ip.SYN | Ip.ACK, o, 0, 0);
    }

    private void ack() { segment(sndNxt, Ip.ACK, sackBlocks(), 0, 0); }

    /** Tramos que llegaron adelantados (SACK), empezando por el del último paquete. */
    private byte[] sackBlocks() {
        if (!sackOk || outOfOrder.isEmpty()) return NO_OPTIONS;
        int last = outOfOrder.get(outOfOrder.size() - 1).seq;
        ArrayList<Seg> sorted = new ArrayList<>(outOfOrder);
        Collections.sort(sorted, (x, y) -> Integer.compare(x.seq - rcvNxt, y.seq - rcvNxt));
        ArrayList<int[]> blocks = new ArrayList<>();
        for (Seg s : sorted) {
            int end = s.seq + s.data.length;
            int[] b = blocks.isEmpty() ? null : blocks.get(blocks.size() - 1);
            if (b != null && s.seq - b[1] <= 0) {
                if (end - b[1] > 0) b[1] = end;
            } else {
                blocks.add(new int[] {s.seq, end});
            }
        }
        for (int i = 0; i < blocks.size(); i++) {
            int[] b = blocks.get(i);
            if (last - b[0] >= 0 && last - b[1] < 0) { blocks.add(0, blocks.remove(i)); break; }
        }
        int n = Math.min(4, blocks.size());
        byte[] o = new byte[4 + 8 * n];
        o[0] = o[1] = 1;
        o[2] = 5;
        o[3] = (byte) (2 + 8 * n);
        for (int i = 0; i < n; i++) {
            Ip.put32(o, 4 + 8 * i, blocks.get(i)[0]);
            Ip.put32(o, 8 + 8 * i, blocks.get(i)[1]);
        }
        return o;
    }

    // ---- Cierre ----

    private void finishIfDone(long now) {
        if (state != OPEN || !finAcked || !appFin || !toUpstream.isEmpty()) return;
        closeSocket();
        state = LINGER;
        timerAt = now + 5000 * MS;
        engine.wantTimer(timerAt);
    }

    /** Corta avisándole a la app. */
    void abort() {
        if (state == DEAD) return;
        if (state != LINGER) segment(state == CONNECTING ? 0 : sndNxt, Ip.RST | Ip.ACK, NO_OPTIONS, 0, 0);
        close(true);
    }

    void close(boolean reset) {
        if (state == DEAD) return;
        state = DEAD;
        timerAt = 0;
        if (reset && channel != null && channel.isOpen()) {
            try { channel.socket().setSoLinger(true, 0); } catch (IOException | RuntimeException ignored) { }
        }
        closeSocket();
        toUpstream.clear();
        outOfOrder.clear();
        engine.forget(this);
    }

    private void closeSocket() {
        if (sk != null) sk.cancel();
        try { if (channel != null) channel.close(); } catch (IOException ignored) { }
    }
}

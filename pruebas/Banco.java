import app.redfloja.core.*;
import java.io.*;
import java.lang.reflect.Field;
import java.net.*;

/** Corre el motor real sobre un túnel de Linux. Sólo para pruebas: 10.222.0.5 equivale a esta máquina. */
public class Banco {
    public static void main(String[] a) throws Exception {
        FileDescriptor fd = new FileDescriptor();
        Field f = FileDescriptor.class.getDeclaredField("fd");
        f.setAccessible(true);
        f.setInt(fd, Integer.parseInt(a[0]));
        FileInputStream in = new FileInputStream(fd);
        FileOutputStream out = new FileOutputStream(fd);
        Tun tun = new Tun() {
            public int read(byte[] b) throws IOException { return in.read(b); }
            public void write(byte[] p) throws IOException { out.write(p); }
        };
        Engine e = new Engine(tun, Profile.NONE, (pr, ip, port) -> System.out.println("DEST " + pr + " " + ip + " " + port)) {
            @Override protected InetSocketAddress target(int ip, int port) throws IOException {
                InetSocketAddress t = super.target(ip, port);
                if (!t.getAddress().getHostAddress().equals("10.222.0.5")) throw new IOException("fuera de prueba");
                return new InetSocketAddress("127.0.0.1", port);
            }
            @Override protected int origin(InetSocketAddress from) { return 10 << 24 | 222 << 16 | 5; }
        };
        Thread r = new Thread(e::readLoop); r.setDaemon(true); r.start();
        Thread m = new Thread(e); m.setDaemon(true); m.start();
        BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
        System.out.println("LISTO");
        for (String l; (l = br.readLine()) != null; ) {
            if (l.equals("s")) { System.out.println("ACTIVAS " + e.activeConnections() + " " + m.isAlive()); continue; }
            String[] v = l.split(" ");
            int[] n = new int[7];
            for (int i = 0; i < 7; i++) n[i] = Integer.parseInt(v[i]);
            e.setProfile(new Profile(n[0], n[1], n[2], n[3], n[4], n[5], n[6]));
            System.out.println("OK");
        }
        System.exit(0);
    }
}

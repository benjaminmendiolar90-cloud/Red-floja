package app.redfloja;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import java.io.FileDescriptor;
import java.io.IOException;

import app.redfloja.core.Tun;

/** Conecta el motor con la interfaz VPN que entrega Android. */
final class AndroidTun implements Tun {
    private final FileDescriptor fd;
    private final StructPollfd[] poll = {new StructPollfd()};

    AndroidTun(FileDescriptor fd) {
        this.fd = fd;
        poll[0].fd = fd;
        poll[0].events = (short) OsConstants.POLLIN;
    }

    @Override public int read(byte[] buffer) throws IOException {
        try {
            // Espera de a un segundo para poder terminar cuando se detiene.
            if (Os.poll(poll, 1000) == 0) return 0;
            if ((poll[0].revents & OsConstants.POLLIN) == 0) return -1;
            return Os.read(fd, buffer, 0, buffer.length);
        } catch (ErrnoException e) {
            if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) return 0;
            throw new IOException(e);
        }
    }

    @Override public void write(byte[] packet) throws IOException {
        try {
            Os.write(fd, packet, 0, packet.length);
        } catch (ErrnoException e) {
            // Si el sistema no tiene lugar, el paquete se pierde como en cualquier red.
            if (e.errno != OsConstants.EAGAIN && e.errno != OsConstants.ENOBUFS && e.errno != OsConstants.EINTR) {
                throw new IOException(e);
            }
        }
    }
}

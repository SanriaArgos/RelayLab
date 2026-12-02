package relaylab;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

final class Limits {
    final AtomicBoolean stopped = new AtomicBoolean();
    final long start = System.nanoTime();
    final long operationsEnd = start + TimeUnit.SECONDS.toNanos(60);
    final long hardEnd = start + TimeUnit.SECONDS.toNanos(110);
    final long interval;
    long firstSend, lastSend;
    int sent, operations, cleanup;

    Limits(int rate) {
        if (rate < 1 || rate > 20) throw new IllegalArgumentException("rate must be 1..20");
        interval = (1_000_000_000L + rate - 1) / rate;
    }

    void check(long deadline, boolean deleting) throws IOException {
        if (System.nanoTime() >= Math.min(deadline, hardEnd) || (!deleting && (stopped.get() || System.nanoTime() >= operationsEnd || operations >= 900)))
            throw new IOException("cancelled");
    }

    void validateSend(int size, boolean deleting) throws IOException {
        if (size > 1200 || size < 20 || sent >= 1000 || (!deleting && operations >= 900) || (deleting && cleanup >= 100))
            throw new IOException("budget or datagram limit");
    }

    long send(DatagramSocket socket, byte[] data, long deadline, boolean deleting) throws Exception {
        validateSend(data.length, deleting);
        long next = lastSend == 0 ? 0 : lastSend + interval;
        while (System.nanoTime() < next) {
            check(deadline, deleting);
            TimeUnit.NANOSECONDS.sleep(Math.min(next - System.nanoTime(), 10_000_000L));
        }
        check(deadline, deleting);
        socket.send(new DatagramPacket(data, data.length));
        lastSend = System.nanoTime();
        if (sent == 0) firstSend = lastSend;
        sent++;
        if (deleting) cleanup++; else operations++;
        return lastSend;
    }

    double window() {
        return sent == 0 ? 0 : (lastSend - firstSend + interval) / 1e9;
    }
}

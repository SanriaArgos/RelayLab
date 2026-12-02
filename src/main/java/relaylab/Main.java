package relaylab;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class Main {
    record Config(String profile, int rate, int payload, String report, boolean dryRun) {
        int cycles() {
            return switch (profile) {
                case "stable", "stop" -> 1;
                case "smoke" -> 2;
                default -> 10;
            };
        }
        int echoes() {
            return switch (profile) {
                case "stable" -> 50;
                case "smoke" -> 3;
                default -> 5;
            };
        }
    }

    static Config parse(String[] args) {
        String profile = "churn", report = "report.json";
        int rate = 5, payload = 256;
        boolean dry = false;
        Set<String> keys = new HashSet<>();
        for (String arg : args) {
            String[] parts = arg.split("=", 2);
            if (!keys.add(parts[0])) throw new IllegalArgumentException("duplicate option");
            if (arg.equals("--dry-run")) {
                dry = true;
                continue;
            }
            if (parts.length != 2) throw new IllegalArgumentException("option requires value");
            switch (parts[0]) {
                case "--profile" -> profile = parts[1];
                case "--rate" -> rate = Integer.parseInt(parts[1]);
                case "--payload" -> payload = Integer.parseInt(parts[1]);
                case "--report" -> report = parts[1];
                case "--server" -> TurnClient.checkTarget(parts[1]);
                default -> throw new IllegalArgumentException("unknown option");
            }
        }
        if (!Set.of("churn", "stable", "smoke", "stop").contains(profile)) throw new IllegalArgumentException("invalid profile");
        if (rate < 1 || rate > 20 || payload < 64 || payload > 512) throw new IllegalArgumentException("invalid rate or payload");
        if (!report.matches("[A-Za-z0-9_-]+\\.json")) throw new IllegalArgumentException("invalid report name");
        TurnClient.checkTarget(TurnClient.SERVER);
        return new Config(profile, rate, payload, report, dry);
    }

    static void echo(TurnClient a, TurnClient b, int cycle, int seq, int size, Report report) throws Exception {
        byte[] expected = Wire.payload(size, cycle, seq);
        long start = a.sendData(expected);
        report.echoSent++;
        report.bytesSent += size;
        try {
            long deadline = Math.min(a.limits.operationsEnd, start + 2_000_000_000L);
            byte[] data = b.receiveData(expected, deadline);
            if (data == null) {
                report.timeout++;
                return;
            }
            b.sendData(data);
            byte[] actual = a.receiveData(expected, deadline);
            report.verify(expected, actual, start);
        } catch (Exception ex) {
            report.echoCancelled++;
            throw ex;
        }
    }

    static boolean cycle(Config config, int cycle, String user, String password, Limits limits, Report report) {
        report.started++;
        long setupStart = System.nanoTime();
        TurnClient a = null, b = null;
        boolean ok = false, cancelled = false;
        int before = report.verified;
        try {
            a = new TurnClient("A", user, password, limits, report);
            b = new TurnClient("B", user, password, limits, report);
            if (a.socket.getLocalPort() == b.socket.getLocalPort()) throw new IllegalStateException("same port");
            if (cycle == 1) a.binding();
            a.allocate();
            b.allocate();
            a.permission(b);
            b.permission(a);
            report.setup.add((System.nanoTime() - setupStart) / 1e6);
            for (int seq = 1; seq <= config.echoes(); seq++) {
                echo(a, b, cycle, seq, config.payload(), report);
                if (config.profile().equals("stop")) {
                    limits.stopped.set(true);
                    report.stop = "controlled_timeout";
                    throw new java.net.SocketTimeoutException("controlled timeout");
                }
                if (seq == Math.max(1, config.echoes() / 2)) {
                    a.refresh();
                    b.refresh();
                }
            }
            ok = report.verified - before == config.echoes();
        } catch (Exception ex) {
            cancelled = limits.stopped.get() || System.nanoTime() >= limits.operationsEnd || limits.operations >= 900;
            report.event("cycle=" + cycle + " " + (cancelled ? "cancelled" : "failed") + " cause=" + ex.getClass().getSimpleName());
            if (cancelled && report.stop.equals("completed")) report.stop = "cancelled";
        } finally {
            long start = System.nanoTime();
            long deadline = Math.min(limits.hardEnd, start + 10_000_000_000L);
            boolean cleanA = a == null || a.delete(deadline);
            boolean cleanB = b == null || b.delete(deadline);
            if (a != null) a.close();
            if (b != null) b.close();
            report.cleanup.add((System.nanoTime() - start) / 1e6);
            if (!cleanA || !cleanB) {
                report.stop = "cleanup_unconfirmed";
                ok = false;
            }
        }
        if (cancelled) report.cancelled++;
        else if (ok) report.success++;
        else report.failed++;
        return !cancelled && report.possible == 0;
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("--help")) {
            System.out.println("--profile=churn|stable|smoke|stop --rate=1..20 --payload=64..512 --report=name.json --dry-run");
            return;
        }
        Config config;
        try {
            config = parse(args);
        } catch (IllegalArgumentException ex) {
            System.err.println("Invalid options. Use --help.");
            System.exit(2);
            return;
        }
        if (config.dryRun()) {
            System.out.printf("coturn=%s:3478/udp cycles=%d echoes=%d rate=%d payload=%d max=1000 deadline=110s%n", TurnClient.SERVER, config.cycles(), config.echoes(), config.rate(), config.payload());
            return;
        }
        String user = System.getenv("TURN_USER"), password = System.getenv("TURN_PASSWORD");
        if (user == null || password == null || !user.matches("[A-Za-z0-9_-]{1,64}") || !password.matches("[A-Za-z0-9_-]{12,128}")) {
            System.err.println("Set TURN_USER and TURN_PASSWORD in environment.");
            System.exit(2);
            return;
        }
        Limits limits = new Limits(config.rate());
        Report report = new Report();
        CountDownLatch finished = new CountDownLatch(1);
        Thread hook = new Thread(() -> {
            limits.stopped.set(true);
            try {
                finished.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });
        Runtime.getRuntime().addShutdownHook(hook);
        try {
            for (int i = 1; i <= config.cycles(); i++) {
                if (limits.stopped.get() || System.nanoTime() >= limits.operationsEnd || limits.operations >= 900) {
                    report.stop = "cancelled";
                    break;
                }
                if (!cycle(config, i, user, password, limits, report)) {
                    if (report.stop.equals("completed")) report.stop = "cycle_failed";
                    break;
                }
            }
            report.write(Path.of("/reports", config.report()), config.profile(), config.payload(), limits);
        } finally {
            finished.countDown();
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException ignored) {
            }
        }
        if (config.profile().equals("stop") && report.cancelled == 1 && report.possible == 0 && report.verified > 0) return;
        if (report.success != config.cycles() || report.unconfirmed != 0) System.exit(1);
    }
}

package relaylab;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class Report {
    int started, success, failed, cancelled, allocated, deleted, possible, activePeak, unconfirmed;
    int echoSent, verified, timeout, mismatch, duplicate, invalid, late, echoCancelled;
    long bytesSent, bytesVerified;
    final List<Double> rtt = new ArrayList<>(), setup = new ArrayList<>(), cleanup = new ArrayList<>();
    final List<String> events = new ArrayList<>();
    final Set<String> verifiedIds = new HashSet<>();
    String stop = "completed";

    void event(String event) {
        events.add(event);
    }

    String id(byte[] data) {
        return HexFormat.of().formatHex(Arrays.copyOf(data, 12));
    }

    boolean wasVerified(byte[] data) {
        return data.length >= 12 && verifiedIds.contains(id(data));
    }

    void verify(byte[] expected, byte[] actual, long sendTime) {
        if (actual == null) {
            timeout++;
            return;
        }
        if (!Wire.sameId(expected, actual)) {
            invalid++;
            return;
        }
        if (wasVerified(actual)) {
            duplicate++;
            return;
        }
        if (!Arrays.equals(expected, actual)) {
            mismatch++;
            return;
        }
        verified++;
        bytesVerified += actual.length;
        verifiedIds.add(id(actual));
        rtt.add((System.nanoTime() - sendTime) / 1e6);
        event("echo verified id=" + id(actual) + " bytes=" + actual.length);
    }

    static double percentile(List<Double> values, double p) {
        if (values.isEmpty()) return 0;
        List<Double> sorted = values.stream().sorted().toList();
        return sorted.get((int) Math.ceil(p * sorted.size()) - 1);
    }

    static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\"";
    }

    void write(Path file, String profile, int payload, Limits limits) throws Exception {
        double observation = (System.nanoTime() - limits.start) / 1e9;
        double rate = limits.window() == 0 ? 0 : limits.sent / limits.window();
        String json = "{" + String.join(",\n", List.of(
            "\"profile\":" + quote(profile), "\"payload_size\":" + payload, "\"cycles_started\":" + started,
            "\"cycles_success\":" + success, "\"cycles_failed\":" + failed, "\"cycles_cancelled\":" + cancelled,
            "\"allocated_total\":" + allocated, "\"deleted_confirmed\":" + deleted, "\"active_peak\":" + activePeak,
            "\"active_possible\":" + possible, "\"cleanup_unconfirmed\":" + unconfirmed, "\"echo_sent\":" + echoSent,
            "\"echo_verified\":" + verified, "\"echo_timeout\":" + timeout, "\"echo_mismatch\":" + mismatch,
            "\"echo_duplicate\":" + duplicate, "\"echo_cancelled\":" + echoCancelled, "\"invalid\":" + invalid,
            "\"late\":" + late, "\"payload_bytes_sent\":" + bytesSent, "\"payload_bytes_verified\":" + bytesVerified,
            "\"echo_success_rate\":" + (echoSent == 0 ? 0 : (double) verified / echoSent),
            "\"sent_datagrams\":" + limits.sent, "\"operations_datagrams\":" + limits.operations, "\"cleanup_datagrams\":" + limits.cleanup,
            "\"send_window_s\":" + limits.window(), "\"actual_rate_datagrams_s\":" + rate,
            "\"observation_s\":" + observation, "\"goodput_bytes_s\":" + bytesVerified / observation,
            "\"latency_n\":" + rtt.size(), "\"latency_p50_ms\":" + (rtt.isEmpty() ? "null" : percentile(rtt, .5)),
            "\"latency_p95_ms\":" + (rtt.isEmpty() ? "null" : percentile(rtt, .95)), "\"latency_ms\":" + rtt,
            "\"setup_ms\":" + setup, "\"cleanup_ms\":" + cleanup, "\"stop\":" + quote(stop),
            "\"events\":[" + String.join(",", events.stream().map(Report::quote).toList()) + "]")) + "}\n";
        Files.writeString(file, json);
        System.out.printf(Locale.ROOT, "cycles=%d/%d echo=%d/%d bytes=%d rate=%.2f allocations=%d cleanup_unconfirmed=%d stop=%s%n", success, started, verified, echoSent, bytesVerified, rate, possible, unconfirmed, stop);
    }
}

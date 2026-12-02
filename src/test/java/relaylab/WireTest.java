package relaylab;

import org.junit.jupiter.api.Test;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class WireTest {
    static byte[] packet(int type, byte[] id, int attribute, byte[] value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ByteBuffer.allocate(20).putShort((short) type).putShort((short) 0).putInt(Wire.COOKIE).put(id).array());
        if (value != null) Wire.putAttr(out, attribute, value);
        byte[] result = out.toByteArray();
        ByteBuffer.wrap(result).putShort(2, (short) (result.length - 20));
        return result;
    }

    @Test
    void headerTlvAndCorrelation() {
        byte[] id = Wire.id();
        byte[] p = packet(0x0101, id, 0x8022, new byte[]{1, 2, 3});
        assertTrue(Wire.correlated(Wire.parse(p), 1, id));
        assertFalse(Wire.correlated(Wire.parse(p), 3, id));
        assertFalse(Wire.correlated(Wire.parse(p), 1, Wire.id()));
        assertThrows(IllegalArgumentException.class, () -> Wire.parse(Arrays.copyOf(p, p.length - 1)));
        p[4] = 0;
        assertThrows(IllegalArgumentException.class, () -> Wire.parse(p));
    }

    @Test
    void xorAddress() throws Exception {
        byte[] data = ByteBuffer.allocate(8).putShort((short) 1).putShort((short) (49160 ^ (Wire.COOKIE >>> 16))).putInt(0xAC1E5002 ^ Wire.COOKIE).array();
        assertEquals(new InetSocketAddress("172.30.80.2", 49160), Wire.address(data));
        assertThrows(IllegalArgumentException.class, () -> Wire.address(new byte[4]));
    }

    @Test
    void invalidRequiredAndRedirect() {
        assertThrows(IllegalArgumentException.class, () -> Wire.parse(packet(0x0101, Wire.id(), 0x007F, new byte[0])));
        assertThrows(IllegalArgumentException.class, () -> Wire.parse(packet(0x0113, Wire.id(), Wire.ALTERNATE, new byte[8])));
    }

    @Test
    void authenticationAndIntegrity() throws Exception {
        byte[] realm = "relaylab".getBytes(), nonce = {1, 2, 3};
        byte[] key = Wire.key("test", realm, "fixture_password");
        byte[] p = Wire.sign(packet(3, Wire.id(), 0x0019, new byte[]{17, 0, 0, 0}), "test", realm, nonce, key);
        assertTrue(Wire.integrity(Wire.parse(p), key));
        p[p.length - 1] ^= 1;
        assertFalse(Wire.integrity(Wire.parse(p), key));
        Wire.Packet unauthorized = Wire.parse(packet(0x0113, Wire.id(), Wire.ERROR, new byte[]{0, 0, 4, 1}));
        Wire.Packet stale = Wire.parse(packet(0x0113, Wire.id(), Wire.ERROR, new byte[]{0, 0, 4, 38}));
        assertEquals(401, unauthorized.error());
        assertTrue(TurnClient.staleNonce(stale, 3));
        assertFalse(TurnClient.staleNonce(unauthorized, 3));
    }

    @Test
    void randomPayloadAndCounters() {
        Report report = new Report();
        byte[] a = Wire.payload(256, 1, 1), b = Wire.payload(256, 1, 2);
        assertFalse(Wire.sameId(a, b));
        assertFalse(Wire.sameId(a, Wire.payload(256, 2, 1)));
        report.verify(a, a.clone(), System.nanoTime());
        report.verify(a, a.clone(), System.nanoTime());
        byte[] changed = b.clone();
        changed[20] ^= 1;
        report.verify(b, changed, System.nanoTime());
        report.verify(b, null, System.nanoTime());
        report.verify(b, a, System.nanoTime());
        assertEquals(1, report.verified);
        assertEquals(1, report.duplicate);
        assertEquals(1, report.mismatch);
        assertEquals(1, report.timeout);
        assertEquals(1, report.invalid);
        assertEquals(256, report.bytesVerified);
        assertEquals(10, Report.percentile(java.util.stream.IntStream.rangeClosed(1,20).mapToDouble(i -> i).boxed().toList(), .5));
        assertEquals(19, Report.percentile(java.util.stream.IntStream.rangeClosed(1,20).mapToDouble(i -> i).boxed().toList(), .95));
    }
}

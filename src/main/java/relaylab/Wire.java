package relaylab;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

final class Wire {
    static final int COOKIE = 0x2112A442;
    static final int USERNAME = 0x0006, INTEGRITY = 0x0008, ERROR = 0x0009, LIFETIME = 0x000D;
    static final int PEER = 0x0012, DATA = 0x0013, REALM = 0x0014, NONCE = 0x0015, RELAY = 0x0016, MAPPED = 0x0020;
    static final int FINGERPRINT = 0x8028, ALTERNATE = 0x8023;
    static final SecureRandom RANDOM = new SecureRandom();
    private static final Set<Integer> REQUIRED = Set.of(0x0001, USERNAME, INTEGRITY, ERROR, 0x000A, LIFETIME, PEER, DATA, REALM, NONCE, RELAY, 0x0019, MAPPED);

    record Packet(int type, byte[] id, byte[] bytes, Map<Integer, byte[]> attributes, int integrityOffset) {
        byte[] attr(int type) {
            byte[] value = attributes.get(type);
            if (value == null) throw new IllegalArgumentException("missing attribute " + type);
            return value;
        }
        int lifetime() {
            byte[] value = attr(LIFETIME);
            if (value.length != 4) throw new IllegalArgumentException("invalid lifetime");
            int result = ByteBuffer.wrap(value).getInt();
            if (result < 0) throw new IllegalArgumentException("invalid lifetime");
            return result;
        }
        int error() {
            byte[] value = attr(ERROR);
            if (value.length < 4 || (value[2] & 0xF8) != 0 || (value[2] & 7) < 3 || (value[2] & 7) > 6 || (value[3] & 255) > 99)
                throw new IllegalArgumentException("invalid error");
            return (value[2] & 7) * 100 + (value[3] & 255);
        }
    }

    static byte[] id() {
        byte[] id = new byte[12];
        RANDOM.nextBytes(id);
        return id;
    }

    static Packet parse(byte[] bytes) {
        if (bytes.length < 20 || bytes.length > 1200) throw new IllegalArgumentException("invalid header");
        ByteBuffer b = ByteBuffer.wrap(bytes);
        int type = Short.toUnsignedInt(b.getShort());
        int len = Short.toUnsignedInt(b.getShort());
        if ((type & 0xC000) != 0 || len % 4 != 0 || len != bytes.length - 20 || b.getInt() != COOKIE)
            throw new IllegalArgumentException("invalid header");
        byte[] id = new byte[12];
        b.get(id);
        Map<Integer, byte[]> attrs = new HashMap<>();
        int integrity = -1;
        while (b.hasRemaining()) {
            if (b.remaining() < 4) throw new IllegalArgumentException("truncated attribute");
            int offset = b.position();
            int key = Short.toUnsignedInt(b.getShort());
            int length = Short.toUnsignedInt(b.getShort());
            int padded = (length + 3) & ~3;
            if (padded > b.remaining()) throw new IllegalArgumentException("truncated attribute");
            if (key < 0x8000 && !REQUIRED.contains(key)) throw new IllegalArgumentException("unknown required attribute " + key);
            if (integrity >= 0 && key != FINGERPRINT) throw new IllegalArgumentException("attribute after integrity");
            byte[] value = new byte[length];
            b.get(value);
            b.position(b.position() + padded - length);
            if (attrs.putIfAbsent(key, value) != null) throw new IllegalArgumentException("duplicate attribute");
            if (key == INTEGRITY) {
                if (length != 20) throw new IllegalArgumentException("invalid integrity length");
                integrity = offset;
            }
            if (key == FINGERPRINT) {
                CRC32 crc = new CRC32();
                crc.update(bytes, 0, offset);
                if (length != 4 || b.hasRemaining() || ByteBuffer.wrap(value).getInt() != ((int) crc.getValue() ^ 0x5354554e))
                    throw new IllegalArgumentException("invalid fingerprint");
            }
        }
        if (attrs.containsKey(ALTERNATE)) throw new IllegalArgumentException("redirect rejected");
        return new Packet(type, id, bytes, attrs, integrity);
    }

    static boolean correlated(Packet p, int request, byte[] id) {
        return Arrays.equals(p.id(), id) && (p.type() == (request | 0x0100) || p.type() == (request | 0x0110));
    }

    static InetSocketAddress address(byte[] value) throws Exception {
        if (value.length != 8 || value[0] != 0 || value[1] != 1) throw new IllegalArgumentException("invalid IPv4 XOR address");
        ByteBuffer b = ByteBuffer.wrap(value);
        b.getShort();
        int port = Short.toUnsignedInt(b.getShort()) ^ (COOKIE >>> 16);
        int ip = b.getInt() ^ COOKIE;
        if (port == 0) throw new IllegalArgumentException("invalid port");
        return new InetSocketAddress(InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(ip).array()), port);
    }

    static byte[] key(String user, byte[] realm, String password) throws Exception {
        return MessageDigest.getInstance("MD5").digest((user + ":" + new String(realm, StandardCharsets.UTF_8) + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    static byte[] hmac(byte[] key, byte[] data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(key, "HmacSHA1"));
        return mac.doFinal(data);
    }

    static void putAttr(ByteArrayOutputStream out, int type, byte[] value) {
        out.writeBytes(ByteBuffer.allocate(4).putShort((short) type).putShort((short) value.length).array());
        out.writeBytes(value);
        out.writeBytes(new byte[(4 - value.length % 4) % 4]);
    }

    static byte[] sign(byte[] request, String user, byte[] realm, byte[] nonce, byte[] key) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(request);
        putAttr(out, USERNAME, user.getBytes(StandardCharsets.UTF_8));
        putAttr(out, REALM, realm);
        putAttr(out, NONCE, nonce);
        byte[] prefix = out.toByteArray();
        ByteBuffer.wrap(prefix).putShort(2, (short) (prefix.length - 20 + 24));
        out.reset();
        out.writeBytes(prefix);
        putAttr(out, INTEGRITY, hmac(key, prefix));
        return out.toByteArray();
    }

    static boolean integrity(Packet p, byte[] key) throws Exception {
        if (p.integrityOffset() < 20) return false;
        byte[] prefix = Arrays.copyOf(p.bytes(), p.integrityOffset());
        ByteBuffer.wrap(prefix).putShort(2, (short) (prefix.length - 20 + 24));
        return MessageDigest.isEqual(p.attr(INTEGRITY), hmac(key, prefix));
    }

    static byte[] payload(int size, int cycle, int seq) {
        byte[] data = new byte[size];
        RANDOM.nextBytes(data);
        ByteBuffer.wrap(data).putInt(0x524C4142).putInt(cycle).putInt(seq);
        return data;
    }

    static boolean sameId(byte[] a, byte[] b) {
        return a.length >= 12 && b.length >= 12 && Arrays.equals(a, 0, 12, b, 0, 12);
    }
}

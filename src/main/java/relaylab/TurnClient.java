package relaylab;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.ice4j.Transport;
import org.ice4j.TransportAddress;
import org.ice4j.message.Message;
import org.ice4j.message.MessageFactory;

final class TurnClient implements AutoCloseable {
    static final String SERVER = "172.30.80.2", CLIENT = "172.30.80.3";
    final DatagramSocket socket;
    final InetSocketAddress server;
    final Limits limits;
    final Report report;
    final String name, user, password;
    byte[] realm, nonce, key;
    InetSocketAddress relay, peer;
    int lifetime = -1;
    boolean possibleAllocation, confirmed, permissionGranted;

    TurnClient(String name, String user, String password, Limits limits, Report report) throws Exception {
        this.name = name;
        this.user = user;
        this.password = password;
        this.limits = limits;
        this.report = report;
        server = new InetSocketAddress(InetAddress.getByName(SERVER), 3478);
        socket = new DatagramSocket(new InetSocketAddress(InetAddress.getByName(CLIENT), 0));
        socket.connect(server);
        socket.setSoTimeout(50);
    }

    static void checkTarget(String address) {
        if (!SERVER.equals(address)) throw new IllegalArgumentException("only local coturn is allowed");
    }

    static void checkRelay(InetSocketAddress relay) {
        if (!SERVER.equals(relay.getAddress().getHostAddress()) || relay.getPort() < 49160 || relay.getPort() > 49179)
            throw new IllegalArgumentException("relay outside local range");
    }

    private Wire.Packet receive(long deadline, boolean deleting) throws Exception {
        while (System.nanoTime() < deadline) {
            limits.check(deleting ? deadline : limits.operationsEnd, deleting);
            DatagramPacket datagram = new DatagramPacket(new byte[1201], 1201);
            try {
                socket.receive(datagram);
            } catch (SocketTimeoutException ex) {
                continue;
            }
            if (!server.equals(datagram.getSocketAddress())) {
                report.invalid++;
                continue;
            }
            byte[] data = Arrays.copyOf(datagram.getData(), datagram.getLength());
            try {
                Wire.Packet packet = Wire.parse(data);
                Message.decode(data, 0, data.length);
                return packet;
            } catch (Exception ex) {
                report.invalid++;
                report.event("Invalid STUN: " + ex.getMessage());
            }
        }
        return null;
    }

    private Message message(int method, int life, byte[] id) throws Exception {
        Message msg = switch (method) {
            case 1 -> MessageFactory.createBindingRequest();
            case 3 -> MessageFactory.createAllocateRequest((byte) 17, false);
            case 4 -> MessageFactory.createRefreshRequest(life);
            case 8 -> MessageFactory.createCreatePermissionRequest(transport(peer), id);
            default -> throw new IllegalArgumentException("unsupported method");
        };
        msg.setTransactionID(id);
        return msg;
    }

    private TransportAddress transport(InetSocketAddress address) {
        return new TransportAddress(address.getAddress(), address.getPort(), Transport.UDP);
    }

    private Wire.Packet transaction(int method, int life, boolean auth, long deadline, boolean deleting) throws Exception {
        byte[] id = Wire.id();
        byte[] data = message(method, life, id).encode(null);
        if (auth) data = Wire.sign(data, user, realm, nonce, key);
        for (int attempt = 0; attempt < 2; attempt++) {
            limits.send(socket, data, deadline, deleting);
            long waitEnd = Math.min(deadline, System.nanoTime() + (500_000_000L << attempt));
            Wire.Packet packet;
            while ((packet = receive(waitEnd, deleting)) != null) {
                if (!Wire.correlated(packet, method, id)) {
                    report.late++;
                    continue;
                }
                if (auth && packet.type() == (method | 0x0100) && !Wire.integrity(packet, key)) {
                    report.invalid++;
                    continue;
                }
                if (auth && packet.integrityOffset() >= 0 && !Wire.integrity(packet, key)) {
                    report.invalid++;
                    continue;
                }
                report.event(name + " method=" + method + " id=" + java.util.HexFormat.of().formatHex(id) + " status=" + packet.type() + (packet.type() == (method | 0x0110) ? " error=" + packet.error() : ""));
                return packet;
            }
        }
        throw new SocketTimeoutException("transaction timeout");
    }

    private void challenge(Wire.Packet packet) throws Exception {
        byte[] newRealm = packet.attr(Wire.REALM);
        if (!"relaylab".equals(new String(newRealm, StandardCharsets.UTF_8))) throw new IOException("unexpected realm");
        realm = newRealm;
        nonce = packet.attr(Wire.NONCE);
        if (nonce.length == 0) throw new IOException("empty nonce");
        key = Wire.key(user, realm, password);
    }

    static boolean staleNonce(Wire.Packet response, int method) {
        return response.type() == (method | 0x0110) && response.error() == 438;
    }

    private Wire.Packet authenticated(int method, int life, long deadline, boolean deleting) throws Exception {
        Wire.Packet response = transaction(method, life, true, deadline, deleting);
        if (staleNonce(response, method)) {
            challenge(response);
            response = transaction(method, life, true, deadline, deleting);
        }
        return response;
    }

    void binding() throws Exception {
        Wire.Packet response = transaction(1, 0, false, limits.operationsEnd, false);
        if (response.type() != 0x0101) throw new IOException("binding failed");
        Wire.address(response.attr(Wire.MAPPED));
    }

    void allocate() throws Exception {
        Wire.Packet challenge = transaction(3, 0, false, limits.operationsEnd, false);
        if (challenge.type() != 0x0113 || challenge.error() != 401) throw new IOException("expected 401");
        challenge(challenge);
        possibleAllocation = true;
        report.possible++;
        report.activePeak = Math.max(report.activePeak, report.possible);
        Wire.Packet response = authenticated(3, 0, limits.operationsEnd, false);
        if (response.type() != 0x0103) throw new IOException("allocate failed");
        confirmed = true;
        report.allocated++;
        lifetime = response.lifetime();
        relay = Wire.address(response.attr(Wire.RELAY));
        checkRelay(relay);
        if (relay.equals(Wire.address(response.attr(Wire.MAPPED)))) throw new IOException("mapped equals relay");
        report.event(name + " socket=" + socket.getLocalSocketAddress() + " relay=" + relay + " lifetime=" + lifetime);
    }

    void permission(TurnClient other) throws Exception {
        if (!confirmed || !other.confirmed || relay.equals(other.relay)) throw new IOException("invalid relay pair");
        checkRelay(other.relay);
        peer = other.relay;
        Wire.Packet response = authenticated(8, 0, limits.operationsEnd, false);
        if (response.type() != 0x0108) throw new IOException("permission failed");
        permissionGranted = true;
    }

    static void validatePeer(InetSocketAddress peer, boolean granted, int size) throws IOException {
        if (!granted || peer == null || size < 64 || size > 512) throw new IOException("invalid peer or payload");
        checkRelay(peer);
    }

    long sendData(byte[] data) throws Exception {
        validatePeer(peer, permissionGranted, data.length);
        byte[] id = Wire.id();
        Message msg = MessageFactory.createSendIndication(transport(peer), data, id);
        msg.setTransactionID(id);
        return limits.send(socket, msg.encode(null), limits.operationsEnd, false);
    }

    byte[] receiveData(byte[] expected, long deadline) throws Exception {
        Wire.Packet packet;
        while ((packet = receive(deadline, false)) != null) {
            if (packet.type() != 0x0017) {
                report.late++;
                continue;
            }
            try {
                if (!peer.equals(Wire.address(packet.attr(Wire.PEER)))) {
                    report.invalid++;
                    continue;
                }
                byte[] data = packet.attr(Wire.DATA);
                if (Wire.sameId(expected, data)) return data;
                if (report.wasVerified(data)) report.duplicate++;
                else report.invalid++;
            } catch (Exception ex) {
                report.invalid++;
            }
        }
        return null;
    }

    void refresh() throws Exception {
        Wire.Packet response = authenticated(4, 60, limits.operationsEnd, false);
        if (response.type() != 0x0104 || response.lifetime() <= 0) throw new IOException("refresh failed");
        lifetime = response.lifetime();
        report.event(name + " refreshed lifetime=" + lifetime);
    }

    boolean delete(long deadline) {
        if (!possibleAllocation) return true;
        try {
            Wire.Packet response = authenticated(4, 0, deadline, true);
            boolean deleted = response.type() == 0x0104 && response.lifetime() == 0;
            boolean absent = response.type() == 0x0114 && response.error() == 437 && Wire.integrity(response, key);
            if (deleted || absent) {
                report.deleted++;
                report.possible--;
                possibleAllocation = false;
                report.event(name + " deleted confirmed");
                return true;
            }
        } catch (Exception ex) {
            report.event(name + " delete not confirmed");
        }
        report.unconfirmed++;
        report.event(name + " cleanup_unconfirmed lifetime=" + lifetime);
        return false;
    }

    public void close() {
        socket.close();
    }
}

package relaylab;

import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.net.InetSocketAddress;
import static org.junit.jupiter.api.Assertions.*;

class LimitsTest {
    @Test
    void validateOptionsAndPeer() {
        assertEquals(5, Main.parse(new String[]{}).rate());
        assertThrows(IllegalArgumentException.class, () -> Main.parse(new String[]{"--rate=21"}));
        assertThrows(IllegalArgumentException.class, () -> Main.parse(new String[]{"--payload=513"}));
        assertThrows(IllegalArgumentException.class, () -> Main.parse(new String[]{"--server=other"}));
        assertThrows(IllegalArgumentException.class, () -> TurnClient.checkRelay(new InetSocketAddress("172.30.80.2", 3478)));
        assertThrows(IllegalArgumentException.class, () -> TurnClient.checkRelay(new InetSocketAddress("172.30.80.3", 49160)));
        assertDoesNotThrow(() -> TurnClient.checkRelay(new InetSocketAddress("172.30.80.2", 49160)));
        assertThrows(IOException.class, () -> TurnClient.validatePeer(new InetSocketAddress("172.30.80.2", 49160), false, 256));
    }

    @Test
    void budgetAndCancellation() throws Exception {
        Limits limits = new Limits(20);
        assertEquals(50_000_000, limits.interval);
        assertThrows(IOException.class, () -> limits.validateSend(1201, false));
        limits.operations = 900;
        limits.sent = 900;
        assertThrows(IOException.class, () -> limits.validateSend(20, false));
        assertDoesNotThrow(() -> limits.validateSend(20, true));
        limits.cleanup = 100;
        limits.sent = 1000;
        assertThrows(IOException.class, () -> limits.validateSend(20, true));
        Limits stopped = new Limits(5);
        stopped.stopped.set(true);
        assertThrows(IOException.class, () -> stopped.check(stopped.operationsEnd, false));
        assertDoesNotThrow(() -> stopped.check(stopped.hardEnd, true));
    }
}

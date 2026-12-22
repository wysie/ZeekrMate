package io.aawireless.wirelessaamanipulator.helpers.ssl;

import javax.net.ssl.SSLException;
import org.junit.Test;
import static org.junit.Assert.assertThrows;

public class HandshakeFrameTest {
    @Test public void validateControlChannelAndCompleteFrameBeforeTls() throws Exception {
        byte[] frame = {0, 3, 0, 3, 0, 3, 42};
        NioSslPeer.requireHandshakeFrame(frame);
        for (int index = 0; index < 6; index++) {
            byte[] changed = frame.clone();
            changed[index] ^= 1;
            assertThrows(SSLException.class, () -> NioSslPeer.requireHandshakeFrame(changed));
        }
    }
}

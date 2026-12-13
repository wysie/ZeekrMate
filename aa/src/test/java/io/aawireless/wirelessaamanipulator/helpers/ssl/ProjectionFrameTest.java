package io.aawireless.wirelessaamanipulator.helpers.ssl;

import io.aawireless.wirelessaamanipulator.helpers.streams.ByteArrayHandler;
import io.aawireless.wirelessaamanipulator.helpers.Constants;
import java.io.IOException;
import javax.net.ssl.SSLException;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProjectionFrameTest {
    @Test public void unsignedLengthAndMessageHeader() throws Exception {
        assertEquals(65537, NioSSL.plaintextSize(65535, Constants.FLAG_FIRST));
        assertEquals(65535, NioSSL.plaintextSize(65535, Constants.FLAG_LAST));
        assertThrows(SSLException.class, () -> NioSSL.plaintextSize(65536, Constants.FLAG_ALL));
    }

    @Test public void fragmentedUsbReadsStayInOrderAndBounded() throws Exception {
        ByteArrayHandler bytes = new ByteArrayHandler();
        for (int i = 0; i < 70000; i++) bytes.append(new byte[]{(byte)i}, 1);
        assertEquals(65535, bytes.retrieve(65535).length);
        assertEquals((byte)65535, bytes.peek(1)[0]);
        bytes.append(new byte[65536], 65536);
        assertEquals(70001, bytes.available());
        assertThrows(IOException.class, () -> bytes.append(new byte[65536], 65536));
    }
}

package io.aawireless.wirelessaamanipulator.helpers.simulators;

import io.aawireless.wirelessaamanipulator.helpers.AAMessage;
import io.aawireless.wirelessaamanipulator.helpers.ssl.NioSSL;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class ProjectionQueueTest {
    @Test public void wrappingAndEnqueueShareTheSessionMonitor() throws Exception {
        CarSimulator simulator = mock(CarSimulator.class, CALLS_REAL_METHODS);
        simulator.fakeBattery(40); // No session or channel yet.
        NioSSL session = mock(NioSSL.class);
        AAMessage message = mock(AAMessage.class);
        byte[] bytes = {1};
        when(message.getFormated(session)).thenAnswer(call -> {
            assertTrue(Thread.holdsLock(session));
            return bytes;
        });
        doAnswer(call -> {
            assertTrue(Thread.holdsLock(session));
            return null;
        }).when(simulator).send(bytes);
        simulator.enqueue(session, message);
        verify(simulator).send(bytes);
    }
}

package io.aawireless.wirelessaamanipulator.connectors;

import android.net.Network;
import android.util.Log;
import io.aawireless.wirelessaamanipulator.helpers.interfaces.HandshakeCallbacks;
import io.aawireless.wirelessaamanipulator.helpers.wifi.WifiConnector;
import io.aawireless.wirelessaamanipulator.services.MainTaskService;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.util.concurrent.CompletableFuture;
import javax.net.SocketFactory;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class CarWifiTest {
    private final MainTaskService service = mock(MainTaskService.class);
    private final HandshakeCallbacks callbacks = mock(HandshakeCallbacks.class);
    private final WifiConnector connector = mock(WifiConnector.class);
    private final Network network = mock(Network.class);
    private final CarHandshakeClient client = new CarHandshakeClient(null, service, callbacks);

    private Field field(String name) throws Exception {
        Field field = CarHandshakeClient.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @Test public void stoppedJoinCannotPublishLateNetwork() throws Exception {
        when(connector.connectWpa2(any(), anyString(), anyString())).thenAnswer(call -> {
            client.requestStop();
            return CompletableFuture.completedFuture(network);
        });
        try (var ignored = mockStatic(Log.class)) {
            client.joinWifi(connector, "car", "test");
        }
        verify(connector).disconnect(any());
        assertNull(field("wifiNetwork").get(client));
        verify(callbacks, never()).onWifiConnected(any());
    }

    @Test public void bluetoothAndTcpFailuresKeepJoinedNetwork() throws Exception {
        OutputStream out = mock(OutputStream.class);
        doThrow(new IOException("RFCOMM closed")).when(out).write(any(byte[].class));
        field("out").set(client, out);
        field("ip").set(client, "192.0.2.1");
        field("port").set(client, 1234);
        when(connector.connectWpa2(any(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(network));
        when(connector.getNetwork()).thenReturn(network);
        SocketFactory sockets = mock(SocketFactory.class);
        when(network.getSocketFactory()).thenReturn(sockets);
        when(sockets.createSocket()).thenThrow(new IOException("Wi-Fi settling"));
        try (var ignored = mockStatic(Log.class)) {
            client.joinWifi(connector, "car", "test");
        }
        verify(out).write(any(byte[].class));
        verify(callbacks).onWifiConnected(network);
        verify(sockets, atLeastOnce()).createSocket();
        verify(connector, never()).disconnect(any());
        assertSame(network, field("wifiNetwork").get(client));
    }
}

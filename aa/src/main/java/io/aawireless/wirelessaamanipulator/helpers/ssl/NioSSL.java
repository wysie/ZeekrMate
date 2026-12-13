package io.aawireless.wirelessaamanipulator.helpers.ssl;

import static io.aawireless.wirelessaamanipulator.helpers.Constants.FLAG_ALL;
import static io.aawireless.wirelessaamanipulator.helpers.Constants.FLAG_FIRST;

import android.util.Log;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.io.ByteArrayOutputStream;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLException;

import io.aawireless.wirelessaamanipulator.helpers.streams.InOutStream;

public class NioSSL extends NioSslPeer {

    private final SSLEngine engine;

    public NioSSL(SSLEngine engine, InOutStream stream, boolean client, String tag) throws Exception {
        this.engine = engine;
        this.inoutStram = stream;
        if (this.engine.getUseClientMode() != client) throw new IllegalStateException("Unexpected TLS role.");
        this.engine.beginHandshake();
        Log.d(tag, "Begin handshake");

        if (!doHandshake(this.engine, tag) || engine.isInboundDone() || engine.isOutboundDone()) {
            throw new javax.net.ssl.SSLHandshakeException("Projection handshake did not complete.");
        }
        engine.getSession().getPeerCertificates(); // Fails closed if the session has no authenticated peer.
    }

    /** The simulator owns the transport and closes it separately. */
    public synchronized void close() {
        engine.closeOutbound();
    }

    public synchronized byte[] decrypt(byte[] encoded_data, int pos, int i) throws IOException {

        // readraw() has assembled one complete length-delimited projection frame.
        ByteBuffer input = ByteBuffer.wrap(encoded_data, pos, i).slice();
        ByteArrayOutputStream output = new ByteArrayOutputStream(i);
        while (input.hasRemaining()) {
            peerAppData.clear();
            SSLEngineResult result = engine.unwrap(input, peerAppData);
            peerAppData.flip();
            byte[] part = new byte[peerAppData.remaining()];
            peerAppData.get(part);
            output.write(part);
            switch (result.getStatus()) {
                case OK:
                    if (result.bytesConsumed() == 0 && result.bytesProduced() == 0)
                        throw new SSLException("Projection TLS reader made no progress");
                    break;
                case BUFFER_OVERFLOW:
                    peerAppData = enlargeApplicationBuffer(engine, peerAppData);
                    break;
                case BUFFER_UNDERFLOW:
                    throw new SSLException("Incomplete TLS record in projection frame");
                case CLOSED:
                    throw new SSLException("Projection TLS connection closed");
            }
        }
        return output.toByteArray();
    }


    static int plaintextSize(int bytes, byte flag) throws SSLException {
        if (bytes < 0 || bytes > 0xffff) throw new SSLException("Projection frame needs fragmentation");
        return bytes + ((flag == FLAG_FIRST || flag == FLAG_ALL) ? 2 : 0);
    }

    // Wrap and enqueue under the same monitor to preserve TLS record order.
    public synchronized byte[] encrypt(byte[] message, short messageID, byte flag) throws Exception {
        int required = plaintextSize(message == null ? 0 : message.length, flag);
        if (myAppData.capacity() < required) myAppData = ByteBuffer.allocate(required);
        myAppData.clear();

        if (flag == FLAG_FIRST || flag == FLAG_ALL) {
            myAppData.putShort(messageID);
        }
        if (message != null && message.length > 0) {
            myAppData.put(message);
        }
        myAppData.flip();

        ByteArrayOutputStream output = new ByteArrayOutputStream(myAppData.remaining());
        do {
            myNetData.clear();
            SSLEngineResult result = engine.wrap(myAppData, myNetData);
            myNetData.flip();
            byte[] part = new byte[myNetData.remaining()];
            myNetData.get(part);
            output.write(part);
            switch (result.getStatus()) {
                case OK:
                    if (myAppData.hasRemaining() && result.bytesConsumed() == 0)
                        throw new SSLException("Projection TLS writer made no progress");
                    break;
                case BUFFER_OVERFLOW:
                    myNetData = enlargePacketBuffer(engine, myNetData);
                    continue;
                default:
                    throw new SSLException("Could not encrypt projection frame: " + result.getStatus());
            }
        } while (myAppData.hasRemaining());
        return output.toByteArray();
    }


}

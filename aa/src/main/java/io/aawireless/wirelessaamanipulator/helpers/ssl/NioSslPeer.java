package io.aawireless.wirelessaamanipulator.helpers.ssl;

import android.util.Log;

import java.io.IOException;
import java.nio.BufferOverflowException;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLEngineResult.HandshakeStatus;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSession;

import io.aawireless.wirelessaamanipulator.helpers.Util;
import io.aawireless.wirelessaamanipulator.helpers.streams.InOutStream;


/**
 * A class that represents an SSL/TLS peer, and can be extended to create a client or a server.
 * <p/>
 * It makes use of the JSSE framework, and specifically the {@link SSLEngine} logic, which
 * is described by Oracle as "an advanced API, not appropriate for casual use", since
 * it requires the user to implement much of the communication establishment procedure himself.
 * More information about it can be found here: http://docs.oracle.com/javase/8/docs/technotes/guides/security/jsse/JSSERefGuide.html#SSLEngine
 * <p/>
 * {@link NioSslPeer} implements the handshake protocol, required to establish a connection between two peers,
 * which is common for both client and server and provides the abstract  and
 * methods, that need to be implemented by the specific SSL/TLS peer
 * that is going to extend this class.
 *
 * @author <a href="mailto:alex.a.karnezis@gmail.com">Alex Karnezis</a>
 */
public abstract class NioSslPeer {
    static void requireHandshakeFrame(byte[] frame) throws SSLException {
        // A complete control-channel message 3, as emitted by the writer below.
        if (frame == null || frame.length <= 6 || frame[0] != 0 || frame[1] != 3 ||
                (((frame[2] & 255) << 8) | (frame[3] & 255)) != frame.length - 4 ||
                frame[4] != 0 || frame[5] != 3) {
            throw new SSLException("Invalid projection handshake frame");
        }
    }



    private static final String TAG = "AAGateWay";
    protected InOutStream inoutStram;
    /**
     * Will contain this peer's application data in plaintext, that will be later encrypted
     * using {@link SSLEngine#wrap(ByteBuffer, ByteBuffer)} and sent to the other peer. This buffer can typically
     * be of any size, as long as it is large enough to contain this peer's outgoing messages.
     * If this peer tries to send a message bigger than buffer's capacity a {@link BufferOverflowException}
     * will be thrown.
     */
    ByteBuffer myAppData = ByteBuffer.allocate(4 * 16384);

    /**
     * Will contain this peer's encrypted data, that will be generated after {@link SSLEngine#wrap(ByteBuffer, ByteBuffer)}
     * is applied on {@link NioSslPeer#myAppData}. It should be initialized using {@link SSLSession#getPacketBufferSize()},
     * which returns the size up to which, SSL/TLS packets will be generated from the engine under a session.
     * All SSLEngine network buffers should be sized at least this large to avoid insufficient space problems when performing wrap and unwrap calls.
     * All SSLEngine network buffers should be sized at least this large to avoid insufficient space problems when performing wrap and unwrap calls.
     */
    ByteBuffer myNetData = ByteBuffer.allocate(4 * 16384);

    /**
     * Will contain the other peer's (decrypted) application data. It must be large enough to hold the application data
     * from any peer. Can be initialized with {@link SSLSession#getApplicationBufferSize()} for an estimation
     * of the other peer's application data and should be enlarged if this size is not enough.
     */
    ByteBuffer peerAppData = ByteBuffer.allocate(4 * 16384);

    /**
     * Will contain the other peer's encrypted data. The SSL/TLS protocols specify that implementations should produce packets containing at most 16 KB of plaintext,
     * so a buffer sized to this value should normally cause no capacity problems. However, some implementations violate the specification and generate large records up to 32 KB.
     * If the {@link SSLEngine#unwrap(ByteBuffer, ByteBuffer)} detects large inbound packets, the buffer sizes returned by SSLSession will be updated dynamically, so the this peer
     * should check for overflow conditions and enlarge the buffer using the session's (updated) buffer size.
     */
    ByteBuffer peerNetData = ByteBuffer.allocate(4 * 16384);

    /**
     * Will be used to execute tasks that may emerge during handshake in parallel with the server's main thread.
     */


    /**
     * Implements the handshake protocol between two peers, required for the establishment of the SSL/TLS connection.
     * During the handshake, encryption configuration information - such as the list of available cipher suites - will be exchanged
     * and if the handshake is successful will lead to an established SSL/TLS session.
     * <p>
     * <p/>
     * A typical handshake will usually contain the following steps:
     *
     * <ul>
     *   <li>1. wrap:     ClientHello</li>
     *   <li>2. unwrap:   ServerHello/Cert/ServerHelloDone</li>
     *   <li>3. wrap:     ClientKeyExchange</li>
     *   <li>4. wrap:     ChangeCipherSpec</li>
     *   <li>5. wrap:     Finished</li>
     *   <li>6. unwrap:   ChangeCipherSpec</li>
     *   <li>7. unwrap:   Finished</li>
     * </ul>
     * <p/>
     * Handshake is also used during the end of the session, in order to properly close the connection between the two peers.
     * A proper connection close will typically include the one peer sending a CLOSE message to another, and then wait for
     * the other's CLOSE message to close the transport link. The other peer from his perspective would read a CLOSE message
     * from his peer and then enter the handshake procedure to send his own CLOSE message as well.
     *
     * @param engine - the engine that will be used for encryption/decryption of the data exchanged with the other peer.
     * @return True if the connection handshake was successful or false if an error occurred.
     * @throws IOException - if an error occurs during read/write to the socket channel.
     */
    boolean doHandshake(SSLEngine engine, String TAG) throws Exception {

        SSLEngineResult result;
        ByteBuffer empty = ByteBuffer.allocate(0);
        myNetData.clear();
        peerNetData.clear();
        HandshakeStatus handshakeStatus = engine.getHandshakeStatus();

        boolean needMorePeerBytes = true;
        while (handshakeStatus != SSLEngineResult.HandshakeStatus.FINISHED && handshakeStatus != SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING) {
            byte[] buffer;
            Log.d(TAG, handshakeStatus.toString());
            switch (handshakeStatus) {
                case NEED_UNWRAP:
                    if (needMorePeerBytes || peerNetData.position() == 0) {
                        buffer = inoutStram.readraw();
                        requireHandshakeFrame(buffer);
                        int needed = peerNetData.position() + buffer.length - 6;
                        if (needed > peerNetData.capacity()) {
                            ByteBuffer grown = ByteBuffer.allocate(needed);
                            peerNetData.flip();
                            grown.put(peerNetData);
                            peerNetData = grown;
                        }
                        peerNetData.put(buffer, 6, buffer.length - 6);
                    }
                    peerNetData.flip();
                    peerAppData.clear();
                    result = engine.unwrap(peerNetData, peerAppData);
                    peerNetData.compact();
                    handshakeStatus = result.getHandshakeStatus();
                    needMorePeerBytes = result.getStatus() == SSLEngineResult.Status.BUFFER_UNDERFLOW;
                    if (needMorePeerBytes && peerNetData.position() >= engine.getSession().getPacketBufferSize())
                        throw new SSLException("Incomplete oversized projection handshake record");
                    if (result.getStatus() == SSLEngineResult.Status.BUFFER_OVERFLOW)
                        peerAppData = enlargeApplicationBuffer(engine, peerAppData);
                    if (result.getStatus() == SSLEngineResult.Status.CLOSED) return false;
                    if (result.getStatus() == SSLEngineResult.Status.OK && result.bytesConsumed() == 0 &&
                            result.bytesProduced() == 0 && handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_UNWRAP)
                        throw new SSLException("Projection handshake made no progress");
                    break;
                case NEED_WRAP:
                    myNetData.clear();
                    result = engine.wrap(empty, myNetData);
                    handshakeStatus = result.getHandshakeStatus();
                    if (result.getStatus() == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                        myNetData = enlargePacketBuffer(engine, myNetData);
                        break;
                    }
                    if (result.getStatus() != SSLEngineResult.Status.OK)
                        throw new SSLException("Could not send projection handshake: " + result.getStatus());
                    myNetData.flip();
                    if (myNetData.hasRemaining()) {
                        // Projection message 3 carries TLS handshake records.
                        int bodySize = myNetData.remaining() + 2;
                        ByteBuffer frame = ByteBuffer.allocate(bodySize + 4);
                        frame.put((byte) 0).put((byte) 3).putShort((short) bodySize).putShort((short) 3);
                        frame.put(myNetData);
                        inoutStram.write(frame.array());
                    } else if (handshakeStatus == HandshakeStatus.NEED_WRAP) {
                        throw new SSLException("Projection handshake writer made no progress");
                    }
                    break;
                case NEED_TASK:
                    Log.d(TAG, "Need task");
                    Runnable task;
                    while ((task = engine.getDelegatedTask()) != null) {
                        task.run();
                    }
                    handshakeStatus = engine.getHandshakeStatus();
                    break;
                case FINISHED:
                    Log.d(TAG, "Handsake status is finished, we are done with the handshake");
                    break;
                case NOT_HANDSHAKING:
                    break;
                default:
                    throw new IllegalStateException("Invalid SSL status: " + handshakeStatus);
            }
        }
        Log.d(TAG, "Handshake completed");
        return true;

    }

    protected ByteBuffer enlargePacketBuffer(SSLEngine engine, ByteBuffer buffer) {
        return enlargeBuffer(buffer, engine.getSession().getPacketBufferSize());
    }

    protected ByteBuffer enlargeApplicationBuffer(SSLEngine engine, ByteBuffer buffer) {
        return enlargeBuffer(buffer, engine.getSession().getApplicationBufferSize());
    }

    /**
     * Compares <code>sessionProposedCapacity<code> with buffer's capacity. If buffer's capacity is smaller,
     * returns a buffer with the proposed capacity. If it's equal or larger, returns a buffer
     * with capacity twice the size of the initial one.
     *
     * @param buffer                  - the buffer to be enlarged.
     * @param sessionProposedCapacity - the minimum size of the new buffer, proposed by {@link SSLSession}.
     * @return A new buffer with a larger capacity.
     */
    protected ByteBuffer enlargeBuffer(ByteBuffer buffer, int sessionProposedCapacity) {
        if (sessionProposedCapacity > buffer.capacity()) {
            buffer = ByteBuffer.allocate(sessionProposedCapacity);
        } else {
            buffer = ByteBuffer.allocate(buffer.capacity() * 2);
        }
        return buffer;
    }



    /**
     * This method should be called when this peer wants to explicitly close the connection
     * or when a close message has arrived from the other peer, in order to provide an orderly shutdown.
     * <p/>
     * It first calls {@link SSLEngine#closeOutbound()} which prepares this peer to send its own close message and
     * sets {@link SSLEngine} to the <code>NEED_WRAP</code> state. Then, it delegates the exchange of close messages
     * to the handshake method and finally, it closes socket channel.
     *
     * @param socketChannel - the transport link used between the two peers.
     * @param engine        - the engine used for encryption/decryption of the data exchanged between the two peers.
     * @throws IOException if an I/O error occurs to the socket channel.
     */
    protected void closeConnection(SocketChannel socketChannel, SSLEngine engine) throws IOException {
        engine.closeOutbound();
        //doHandshake(socketChannel, engine);
        socketChannel.close();
    }

    /**
     * In addition to orderly shutdowns, an unorderly shutdown may occur, when the transport link (socket channel)
     * is severed before close messages are exchanged. This may happen by getting an -1 or {@link IOException}
     * when trying to read from the socket channel, or an {@link IOException} when trying to write to it.
     * In both cases {@link SSLEngine#closeInbound()} should be called and then try to follow the standard procedure.
     *
     * @param socketChannel - the transport link used between the two peers.
     * @param engine - the engine used for encryption/decryption of the data exchanged between the two peers.
     * @throws IOException if an I/O error occurs to the socket channel.
     */


}
/* ----------------------------------------------------------------------------
 * Copyright (C) 2017      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO ZMTP Transport Framework
 * ----------------------------------------------------------------------------
 * Licensed under the European Space Agency Public License, Version 2.0
 * You may not use this file except in compliance with the License.
 *
 * Except as expressly set forth in this License, the Software is provided to
 * You on an "as is" basis and without warranties of any kind, including without
 * limitation merchantability, fitness for a particular purpose, absence of
 * defects or errors, accuracy or non-infringement of intellectual property rights.
 * 
 * See the License for the specific language governing permissions and
 * limitations under the License. 
 * ----------------------------------------------------------------------------
 */
package esa.mo.mal.transport.zmtp;

import esa.mo.mal.impl.transport.chain.ChainSettings;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;
import org.zeromq.ZContext;
import org.zeromq.ZFrame;
import org.zeromq.ZMQ;
import org.zeromq.ZMQException;
import org.zeromq.ZMsg;

/**
 * The ZMTP {@link LinkDriver}: a ROUTER socket receiving from every peer, and
 * one DEALER socket per peer for outgoing messages, as the transport has always
 * used them. MAL URIs ({@code malzmtp://host:port}) are mapped to ZMTP
 * endpoints by the transport's {@link ZMTPURIMapping}.
 *
 * <p>
 * The ROUTER does not tie a message to a link the transport can reply on, so
 * every inbound frame arrives on one receive-only link, {@link #inboundLink()};
 * replies go out through a DEALER to the sender, as before.
 *
 * <p>
 * Capabilities: ZMTP keeps the messages between two sockets in order and
 * delimits them, so links are ORDERED and FRAMED. They are not RELIABLE in the
 * chain's sense: ZeroMQ connects asynchronously and queues messages, so a send
 * to an unreachable or departed peer does not fail (and queued messages may be
 * lost if the peer never returns). Not DUPLEX: replies use a separate socket.
 *
 * <p>
 * ZeroMQ sockets are not thread safe. A DEALER is created on the connecting
 * thread and then used only under its link's lock (in practice by the egress
 * writer), which also serialises its closing. The ROUTER is created, used and
 * closed by the receiving thread alone.
 */
public final class ZMTPLinkDriver implements LinkDriver {

    /**
     * The URI scheme of ZMTP peers.
     */
    public static final String SCHEME = "malzmtp://";

    private static final Logger LOGGER = Logger.getLogger(ZMTPLinkDriver.class.getName());
    private static final CapabilitySet CAPABILITIES = CapabilitySet.of(Capability.ORDERED,
            Capability.FRAMED);
    private static final int RECEIVE_POLL_MILLIS = 100;

    /**
     * The most messages ZeroMQ queues for one peer before a send waits. A
     * ZeroMQ send returns once the message is queued inside ZeroMQ, and its
     * default limit (1000 messages, whatever their size) would let the frames
     * leave the chain's byte-bounded egress queue at once and accumulate in
     * ZeroMQ instead: with large messages, until the heap is exhausted. A small
     * limit makes the link's send wait, so the egress queue bounds the memory.
     */
    static final long SEND_HIGH_WATER_MARK = 16;

    /**
     * The first and the longest wait, in nanoseconds, before a send retries
     * while ZeroMQ's queue is full: the wait doubles from the first to the
     * longest, so a briefly full queue costs microseconds and a long stall
     * (a slow or absent peer) little CPU.
     */
    private static final long SEND_RETRY_FIRST_NANOS = 10000;
    private static final long SEND_RETRY_MAX_NANOS = 1000000;

    private final ZContext context;
    private final boolean ownsContext;
    private final ZMTPURIMapping mapping;
    private final int maxMessageBytes;
    private volatile String localUri;
    private volatile InboundLink inboundLink;
    private final Set<ZMTPLink> links = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;
    private Thread receiver;

    /**
     * @param context The ZeroMQ context to create sockets in.
     * @param ownsContext True if closing the driver also destroys the context.
     * @param mapping Maps MAL URIs to ZMTP endpoints.
     * @param localUri This node's MAL URI ({@code malzmtp://host:port}); the
     * receiving socket binds to the endpoint it maps to.
     */
    public ZMTPLinkDriver(final ZContext context, final boolean ownsContext,
            final ZMTPURIMapping mapping, final String localUri) {
        this(context, ownsContext, mapping, localUri, ChainSettings.DEFAULT_MAX_MESSAGE_BYTES);
    }

    /**
     * @param context The ZeroMQ context to create sockets in.
     * @param ownsContext True if closing the driver also destroys the context.
     * @param mapping Maps MAL URIs to ZMTP endpoints.
     * @param localUri This node's MAL URI ({@code malzmtp://host:port}); the
     * receiving socket binds to the endpoint it maps to.
     * @param maxMessageBytes The bytes of the longest message to receive;
     * ZeroMQ closes the connection of a peer that sends a longer one, without a
     * log entry, and the peer connects again.
     */
    public ZMTPLinkDriver(final ZContext context, final boolean ownsContext,
            final ZMTPURIMapping mapping, final String localUri, final int maxMessageBytes) {
        this.context = context;
        this.ownsContext = ownsContext;
        this.mapping = mapping;
        this.maxMessageBytes = maxMessageBytes;
        this.localUri = localUri;
        this.inboundLink = new InboundLink(new URI(localUri));
    }

    /**
     * @return The receive-only link every inbound frame arrives on.
     */
    Link inboundLink() {
        return inboundLink;
    }

    @Override
    public String protocol() {
        return "malzmtp";
    }

    @Override
    public CapabilitySet capabilities() {
        return CAPABILITIES;
    }

    @Override
    public Link connect(final URI remote, final Map<String, ?> properties) throws MALException {
        if (closed) {
            throw new MALException("ZMTP link driver is closed");
        }
        final String value = (remote != null) ? remote.getValue() : null;
        if (value == null || !value.startsWith(SCHEME)) {
            throw new MALException("Not a ZMTP URI: " + value);
        }
        final String endpoint = mapping.getRemotePtpZmtpUri(value);
        final ZMQ.Socket socket;
        try {
            socket = context.createSocket(ZMQ.DEALER);
            socket.setLinger(0);
            socket.setSndHWM(SEND_HIGH_WATER_MARK);
            socket.setMaxMsgSize(maxMessageBytes);
            socket.connect(endpoint);
        } catch (ZMQException | IllegalArgumentException ex) {
            throw new MALException("Could not connect to " + value + " (" + endpoint + ")", ex);
        }
        final ZMTPLink link = new ZMTPLink(socket, remote);
        links.add(link);
        if (closed) {
            link.close();
            throw new MALException("ZMTP link driver is closed");
        }
        return link;
    }

    /**
     * Binds the receiving socket and starts delivering inbound frames.
     *
     * @throws MALException If the endpoint cannot be bound (e.g. the port is
     * in use).
     */
    @Override
    public synchronized void listen(final InboundSink sink) throws MALException {
        startReceiving(sink, mapping.getLocalPtpZmtpUri(localUri), false);
    }

    /**
     * Binds the receiving socket to a free port on all interfaces, the first
     * that ZeroMQ finds from 49152, and starts delivering inbound frames. The
     * port of this node's MAL URI becomes the port bound.
     *
     * @param sink The sink of inbound frames.
     * @return The port bound.
     * @throws MALException If no port can be bound.
     */
    public synchronized int listenOnFreePort(final InboundSink sink) throws MALException {
        final int port = startReceiving(sink, "tcp://*", true);
        final java.net.URI current = java.net.URI.create(localUri);
        localUri = current.getScheme() + "://" + current.getHost() + ":" + port;
        inboundLink = new InboundLink(new URI(localUri));
        return port;
    }

    /**
     * Starts the receiving thread, which binds the socket.
     *
     * @param sink The sink of inbound frames.
     * @param endpoint The ZeroMQ endpoint to bind; without a port if
     * {@code freePort}.
     * @param freePort True to bind a free port.
     * @return The port bound if {@code freePort}, otherwise -1.
     * @throws MALException If the endpoint cannot be bound.
     */
    private int startReceiving(final InboundSink sink, final String endpoint,
            final boolean freePort) throws MALException {
        if (closed || receiver != null) {
            throw new MALException("ZMTP driver is " + (closed ? "closed" : "already receiving"));
        }
        final CountDownLatch bound = new CountDownLatch(1);
        final AtomicReference<RuntimeException> failure = new AtomicReference<RuntimeException>();
        final AtomicInteger port = new AtomicInteger(-1);
        receiver = new Thread(() -> receive(endpoint, freePort, port, sink, bound, failure),
                "malzmtp-receive-" + localUri);
        receiver.setDaemon(true);
        receiver.start();
        try {
            if (!bound.await(10, TimeUnit.SECONDS)) {
                throw new MALException("Timed out binding " + endpoint);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new MALException("Interrupted while binding " + endpoint, ex);
        }
        if (failure.get() != null) {
            receiver = null;
            throw new MALException("Could not bind " + endpoint, failure.get());
        }
        return port.get();
    }

    private void receive(final String endpoint, final boolean freePort, final AtomicInteger port,
            final InboundSink sink, final CountDownLatch bound,
            final AtomicReference<RuntimeException> failure) {
        final ZMQ.Socket socket;
        try {
            socket = context.createSocket(ZMQ.ROUTER);
            socket.setLinger(0);
            socket.setReceiveTimeOut(RECEIVE_POLL_MILLIS);
            socket.setMaxMsgSize(maxMessageBytes);
            if (freePort) {
                port.set(socket.bindToRandomPort(endpoint));
            } else {
                socket.bind(endpoint);
            }
        } catch (RuntimeException ex) {
            failure.set(ex);
            bound.countDown();
            return;
        }
        bound.countDown();
        try {
            while (!closed) {
                final ZMsg message;
                try {
                    message = ZMsg.recvMsg(socket);
                } catch (ZMQException ex) {
                    if (!closed) {
                        LOGGER.log(Level.WARNING, "ZMTP receive failed on " + endpoint, ex);
                    }
                    return;
                }
                if (message == null) {
                    continue;
                }
                message.pop(); // the sending peer's identity
                // ZeroMQ applies the maximum to each part of a message
                if (message.contentSize() > maxMessageBytes) {
                    LOGGER.log(Level.WARNING, "Refused a message of " + message.contentSize()
                            + " bytes in " + message.size() + " parts: the maximum is "
                            + maxMessageBytes);
                    message.destroy();
                    continue;
                }
                final byte[] data = join(message);
                message.destroy();
                try {
                    sink.onFrame(inboundLink, ByteBuffer.wrap(data));
                } catch (RuntimeException ex) {
                    LOGGER.log(Level.WARNING, "Inbound sink failed", ex);
                }
            }
        } finally {
            context.destroySocket(socket);
        }
    }

    private static byte[] join(final ZMsg message) {
        int size = 0;
        for (final ZFrame frame : message) {
            size += frame.size();
        }
        final byte[] data = new byte[size];
        int offset = 0;
        for (final ZFrame frame : message) {
            System.arraycopy(frame.getData(), 0, data, offset, frame.size());
            offset += frame.size();
        }
        return data;
    }

    /**
     * Stops receiving and closes every link; destroys the context if the
     * driver owns it. Idempotent.
     */
    @Override
    public void close() {
        final Thread running;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            running = receiver;
        }
        if (running != null && running != Thread.currentThread()) {
            try {
                running.join(TimeUnit.SECONDS.toMillis(5));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        for (final ZMTPLink link : new ArrayList<ZMTPLink>(links)) {
            link.close();
        }
        if (ownsContext) {
            context.destroy();
        }
    }

    /**
     * An outgoing link: one DEALER socket connected to a peer's ROUTER.
     */
    private final class ZMTPLink implements Link {

        private final ZMQ.Socket socket;
        private final URI remote;
        private boolean linkClosed;

        ZMTPLink(final ZMQ.Socket socket, final URI remote) {
            this.socket = socket;
            this.remote = remote;
        }

        /**
         * Queues the frame in ZeroMQ, waiting while ZeroMQ's queue for the peer
         * is full (see {@link #SEND_HIGH_WATER_MARK}). The socket is used under
         * the link's lock, which is released between attempts so that the link
         * can be closed while a send waits.
         */
        @Override
        public void send(final ByteBuffer frame) throws MALException {
            final byte[] bytes = new byte[frame.remaining()];
            frame.duplicate().get(bytes);
            long waitNanos = SEND_RETRY_FIRST_NANOS;
            while (true) {
                synchronized (this) {
                    if (linkClosed) {
                        throw new MALException("ZMTP link to " + remote + " is closed");
                    }
                    try {
                        if (socket.send(bytes, ZMQ.DONTWAIT)) {
                            return;
                        }
                    } catch (ZMQException ex) {
                        throw new MALException("ZMTP send to " + remote + " failed", ex);
                    }
                }
                LockSupport.parkNanos(waitNanos);
                if (Thread.interrupted()) {
                    Thread.currentThread().interrupt();
                    throw new MALException("Interrupted while sending to " + remote);
                }
                waitNanos = Math.min(waitNanos * 2, SEND_RETRY_MAX_NANOS);
            }
        }

        @Override
        public URI remote() {
            return remote;
        }

        @Override
        public synchronized void close() {
            if (linkClosed) {
                return;
            }
            linkClosed = true;
            links.remove(this);
            context.destroySocket(socket);
        }
    }

    /**
     * The link inbound frames arrive on. It cannot send: replies go through a
     * link to the peer.
     */
    private static final class InboundLink implements Link {

        private final URI local;

        InboundLink(final URI local) {
            this.local = local;
        }

        @Override
        public void send(final ByteBuffer frame) throws MALException {
            throw new MALException("The ZMTP inbound link is receive-only");
        }

        @Override
        public URI remote() {
            return local;
        }

        @Override
        public void close() {
            // Nothing held: the driver owns the receiving socket.
        }
    }
}

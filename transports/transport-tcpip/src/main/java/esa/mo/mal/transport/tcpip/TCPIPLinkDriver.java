/* ----------------------------------------------------------------------------
 * Copyright (C) 2014      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO TCP/IP Transport Framework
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
package esa.mo.mal.transport.tcpip;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;

/**
 * The MAL TCP/IP binding as a {@link LinkDriver}: opens {@link TCPIPLink}s to
 * peers ({@link #connect}) and, when created as a server, accepts them
 * ({@link #listen}). Every link, outgoing or accepted, is bidirectional and
 * delivers its inbound frames to the registered sink.
 *
 * <p>
 * Capabilities: TCP is {@code ORDERED} and {@code RELIABLE} per connection,
 * {@code DUPLEX}, and a byte {@code STREAMING} transport whose link layer
 * delivers whole {@code FRAMED} messages (cut on the binding's length field).
 * So the chain inserts neither an ordering nor a reliability stage over it.
 *
 * <p>
 * This driver only moves frames; encoding the MAL/TCP header (which writes the
 * length field) is a codec stage's job, so the bytes on the wire are exactly
 * the encoder's.
 */
public final class TCPIPLinkDriver implements LinkDriver {

    /**
     * The URI scheme of the binding.
     */
    public static final String SCHEME = "maltcp://";

    /**
     * Connect property: the local port to bind an outgoing connection to
     * (Integer or numeric String). Omit for an ephemeral port.
     */
    public static final String LOCAL_PORT_PROPERTY = "localPort";

    /**
     * Default largest frame accepted from a peer: no limit beyond the format's
     * own (a signed 32-bit length), as in the existing transport, so that large
     * messages (e.g. file transfers) keep working. A link that never carries
     * large messages may set a lower bound with {@link #withMaxFrameBytes}.
     */
    public static final int DEFAULT_MAX_FRAME_BYTES = Integer.MAX_VALUE;

    private static final Logger LOGGER = Logger.getLogger(TCPIPLinkDriver.class.getName());
    private static final CapabilitySet CAPABILITIES = CapabilitySet.of(Capability.ORDERED,
            Capability.RELIABLE, Capability.DUPLEX, Capability.STREAMING, Capability.FRAMED);

    private final InetSocketAddress serverBind;
    private final ServerSocket adoptedServer;
    private final int maxFrameBytes;
    private final boolean tcpNoDelay;
    private final int compressionLevel;
    private final Set<TCPIPLink> links = ConcurrentHashMap.newKeySet();
    private volatile InboundSink sink;
    private volatile ServerSocket serverSocket;
    private volatile boolean closed;

    private TCPIPLinkDriver(final InetSocketAddress serverBind, final ServerSocket adoptedServer,
            final int maxFrameBytes) {
        this(serverBind, adoptedServer, maxFrameBytes, false);
    }

    private TCPIPLinkDriver(final InetSocketAddress serverBind, final ServerSocket adoptedServer,
            final int maxFrameBytes, final boolean tcpNoDelay) {
        this(serverBind, adoptedServer, maxFrameBytes, tcpNoDelay, TCPIPLink.NO_COMPRESSION);
    }

    private TCPIPLinkDriver(final InetSocketAddress serverBind, final ServerSocket adoptedServer,
            final int maxFrameBytes, final boolean tcpNoDelay, final int compressionLevel) {
        if (maxFrameBytes < TCPIPLink.LENGTH_FIELD_BYTES) {
            throw new IllegalArgumentException("maxFrameBytes too small: " + maxFrameBytes);
        }
        if (compressionLevel != TCPIPLink.NO_COMPRESSION
                && (compressionLevel < 1 || compressionLevel > 9)) {
            throw new IllegalArgumentException("compression level not between 1 and 9: "
                    + compressionLevel);
        }
        this.serverBind = serverBind;
        this.adoptedServer = adoptedServer;
        this.maxFrameBytes = maxFrameBytes;
        this.tcpNoDelay = tcpNoDelay;
        this.compressionLevel = compressionLevel;
    }

    /**
     * @return A driver that only opens outgoing connections.
     */
    public static TCPIPLinkDriver client() {
        return new TCPIPLinkDriver(null, null, DEFAULT_MAX_FRAME_BYTES);
    }

    /**
     * @param bind The address to accept connections on; port 0 picks a free
     * port (see {@link #localPort()}).
     * @return A driver that accepts connections and can also open them.
     */
    public static TCPIPLinkDriver server(final InetSocketAddress bind) {
        return new TCPIPLinkDriver(bind, null, DEFAULT_MAX_FRAME_BYTES);
    }

    /**
     * @param bound A server socket that is already bound (for example by the
     * existing TCPIPBinding's configuration); the driver accepts on it and
     * closes it when closed.
     * @return A driver that accepts connections on that socket and can also open
     * them.
     */
    public static TCPIPLinkDriver server(final ServerSocket bound) {
        if (bound == null) {
            throw new IllegalArgumentException("bound server socket must not be null");
        }
        return new TCPIPLinkDriver(null, bound, DEFAULT_MAX_FRAME_BYTES);
    }

    /**
     * @param maxBytes The largest frame accepted from a peer; a larger declared
     * length closes the connection.
     * @return A driver with the same role and the given limit.
     */
    public TCPIPLinkDriver withMaxFrameBytes(final int maxBytes) {
        return new TCPIPLinkDriver(serverBind, adoptedServer, maxBytes, tcpNoDelay,
                compressionLevel);
    }

    /**
     * @param noDelay True to disable Nagle's algorithm (TCP_NODELAY) on every
     * connection, sending each frame at once; false (the default) lets TCP
     * coalesce small frames.
     * @return A driver with the same role and limits and the given setting.
     */
    public TCPIPLinkDriver withTcpNoDelay(final boolean noDelay) {
        return new TCPIPLinkDriver(serverBind, adoptedServer, maxFrameBytes, noDelay,
                compressionLevel);
    }

    /**
     * @param level The level, from 1 (fastest) to 9 (smallest), at which every
     * connection compresses what it sends (see {@link TCPIPLink}); received
     * streams are decompressed whatever the setting.
     * @return A driver with the same role and limits that compresses.
     */
    public TCPIPLinkDriver withCompression(final int level) {
        if (level < 1 || level > 9) {
            throw new IllegalArgumentException("compression level not between 1 and 9: " + level);
        }
        return new TCPIPLinkDriver(serverBind, adoptedServer, maxFrameBytes, tcpNoDelay, level);
    }

    @Override
    public String protocol() {
        return "maltcp";
    }

    @Override
    public CapabilitySet capabilities() {
        return CAPABILITIES;
    }

    @Override
    public Link connect(final URI remote, final Map<String, ?> properties) throws MALException {
        if (closed) {
            throw new MALException("TCP link driver is closed");
        }
        if (remote == null) {
            throw new MALException("A remote maltcp:// URI is required to connect");
        }
        final InetSocketAddress target = parse(remote);
        final Socket socket = new Socket();
        try {
            final Integer localPort = localPort(properties);
            if (localPort != null) {
                socket.setReuseAddress(true);
                socket.bind(new InetSocketAddress(localPort));
            }
            socket.connect(target);
            return open(socket);
        } catch (UnknownHostException ex) {
            closeQuietly(socket);
            throw new MALException("Unknown host in " + remote, ex);
        } catch (ConnectException ex) {
            closeQuietly(socket);
            throw new MALException("Could not reach " + remote, ex);
        } catch (IOException ex) {
            closeQuietly(socket);
            throw new MALException("Could not connect to " + remote, ex);
        }
    }

    @Override
    public void listen(final InboundSink sink) throws MALException {
        this.sink = sink;
        if ((serverBind == null && adoptedServer == null) || serverSocket != null) {
            return;
        }
        if (adoptedServer != null) {
            serverSocket = adoptedServer;
        } else {
            try {
                final ServerSocket server = new ServerSocket();
                server.setReuseAddress(true);
                server.bind(serverBind);
                serverSocket = server;
            } catch (IOException ex) {
                throw new MALException("Could not listen on " + serverBind, ex);
            }
        }
        final Thread acceptor = new Thread(this::acceptLoop,
                "maltcp-accept-" + serverSocket.getLocalPort());
        acceptor.setDaemon(true);
        acceptor.start();
    }

    /**
     * @return The port accepting connections, or -1 if not listening.
     */
    public int localPort() {
        final ServerSocket server = serverSocket;
        return (server != null) ? server.getLocalPort() : -1;
    }

    @Override
    public void close() throws MALException {
        closed = true;
        final ServerSocket server = serverSocket;
        if (server != null) {
            try {
                server.close();
            } catch (IOException ex) {
                LOGGER.log(Level.FINE, "Error closing server socket", ex);
            }
        }
        for (final TCPIPLink link : links) {
            link.close();
        }
    }

    void deliver(final TCPIPLink link, final ByteBuffer frame) {
        final InboundSink current = sink;
        if (current == null) {
            LOGGER.log(Level.WARNING, "No inbound sink registered; dropping a frame from {0}",
                    link.remote());
            return;
        }
        current.onFrame(link, frame);
    }

    void linkClosed(final TCPIPLink link) {
        links.remove(link);
        final InboundSink current = sink;
        if (current != null) {
            try {
                current.onClosed(link);
            } catch (RuntimeException ex) {
                LOGGER.log(Level.WARNING, "Link-closed handler failed for " + link.remote(), ex);
            }
        }
    }

    private void acceptLoop() {
        final ServerSocket server = serverSocket;
        while (!closed) {
            try {
                open(server.accept());
            } catch (SocketTimeoutException ex) {
                // An accept timeout set on an adopted socket: keep accepting.
            } catch (SocketException ex) {
                if (!closed) {
                    LOGGER.log(Level.WARNING, "TCP accept failed", ex);
                }
                return;
            } catch (IOException ex) {
                LOGGER.log(Level.WARNING, "Could not set up an accepted TCP connection", ex);
            }
        }
    }

    private TCPIPLink open(final Socket socket) throws IOException {
        if (tcpNoDelay) {
            socket.setTcpNoDelay(true);
        }
        final TCPIPLink link = new TCPIPLink(socket, maxFrameBytes, compressionLevel, this);
        links.add(link);
        if (closed) {
            link.close();
            throw new IOException("TCP link driver is closed");
        }
        link.startReading();
        return link;
    }

    /**
     * Parses {@code maltcp://host:port}, ignoring anything after the port (a
     * service suffix or path).
     */
    static InetSocketAddress parse(final URI uri) throws MALException {
        final String value = uri.getValue();
        if (value == null || !value.startsWith(SCHEME)) {
            throw new MALException("Not a " + SCHEME + " URI: " + value);
        }
        final String rest = value.substring(SCHEME.length());
        final int colon = rest.indexOf(':');
        if (colon <= 0) {
            throw new MALException("No port in " + value);
        }
        int end = colon + 1;
        while (end < rest.length() && Character.isDigit(rest.charAt(end))) {
            end++;
        }
        if (end == colon + 1) {
            throw new MALException("No port in " + value);
        }
        final int port = Integer.parseInt(rest.substring(colon + 1, end));
        if (port > 0xFFFF) {
            throw new MALException("Port out of range in " + value);
        }
        return new InetSocketAddress(rest.substring(0, colon), port);
    }

    private static Integer localPort(final Map<String, ?> properties) throws MALException {
        final Object value = (properties != null) ? properties.get(LOCAL_PORT_PROPERTY) : null;
        if (value == null) {
            return null;
        }
        try {
            return (value instanceof Number) ? ((Number) value).intValue()
                    : Integer.valueOf(value.toString().trim());
        } catch (NumberFormatException ex) {
            throw new MALException("Invalid " + LOCAL_PORT_PROPERTY + ": " + value, ex);
        }
    }

    private static void closeQuietly(final Socket socket) {
        try {
            socket.close();
        } catch (IOException ex) {
            LOGGER.log(Level.FINE, "Error closing socket", ex);
        }
    }
}

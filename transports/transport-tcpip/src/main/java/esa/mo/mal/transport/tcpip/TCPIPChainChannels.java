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

import esa.mo.mal.impl.transport.chain.Chain;
import esa.mo.mal.impl.transport.chain.ChainBuilder;
import esa.mo.mal.impl.transport.chain.ChainSettings;
import esa.mo.mal.transport.gen.GENMessage;
import esa.mo.mal.transport.gen.ReceptionHandler;
import esa.mo.mal.transport.gen.receivers.IncomingMessageHolder;
import esa.mo.mal.transport.gen.sending.ChainChannel;
import esa.mo.mal.transport.gen.sending.ChainChannelSender;
import esa.mo.mal.transport.gen.sending.CodecStage;
import esa.mo.mal.transport.gen.sending.MessageSender;
import esa.mo.mal.transport.gen.sending.OutgoingMessageHolder;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;

/**
 * Channel management for {@link TCPIPTransport}'s chain mode: one {@link Chain}
 * per TCP connection, outgoing or accepted, over a {@link TCPIPLinkDriver}.
 *
 * <p>
 * It replaces the transport's socket plumbing — the per-connection reader
 * threads, data transceivers and sender threads — while the transport keeps its
 * MAL-facing behaviour (endpoints, addressing, encoding, decoding, dispatch,
 * error replies). Bytes are still produced by the transport's
 * {@code encodeMessage} and parsed by its {@code decodeMessage}, so the wire is
 * unchanged; the chains carry them through the bounded priority egress.
 *
 * <p>
 * Each connection is presented to the generic transport as a
 * {@link ReceptionHandler} (exactly as a {@code MessagePoller} was), so replies
 * to a peer travel back over the connection it arrived on, and a closed
 * connection is reported through {@code closeConnection}, which also lets a
 * broker release the state it holds for a lost peer.
 */
final class TCPIPChainChannels implements InboundSink {

    private static final Logger LOGGER = Logger.getLogger(TCPIPChainChannels.class.getName());

    private final TCPIPTransport transport;
    private final TCPIPLinkDriver driver;
    private final ChainSettings settings;
    private final Map<Link, LinkChannel> byLink = new ConcurrentHashMap<Link, LinkChannel>();
    private final Map<String, LinkChannel> outgoing = new ConcurrentHashMap<String, LinkChannel>();
    private volatile boolean closed;

    /**
     * @param transport The transport whose channels these are.
     * @param serverSocket The transport's bound server socket, or null for a
     * pure client.
     * @param settings The chain-mode settings (egress limits).
     */
    TCPIPChainChannels(final TCPIPTransport transport, final ServerSocket serverSocket,
            final ChainSettings settings) {
        this.transport = transport;
        this.driver = ((serverSocket != null) ? TCPIPLinkDriver.server(serverSocket)
                : TCPIPLinkDriver.client()).withTcpNoDelay(transport.tcpNoDelay());
        this.settings = settings;
    }

    /**
     * Registers for inbound frames and, for a server, starts accepting.
     */
    void start() throws MALException {
        driver.listen(this);
    }

    /**
     * Returns the open channel to a peer, connecting if there is none.
     *
     * @param remoteRootURI The peer's root URI as the MAL addresses it.
     * @param host The host to connect to (aliases already resolved).
     * @param port The port to connect to.
     */
    synchronized LinkChannel connect(final String remoteRootURI, final String host,
            final int port) throws MALException {
        final LinkChannel existing = outgoing.get(remoteRootURI);
        if (existing != null && !existing.isClosed()) {
            return existing;
        }
        final Link link = driver.connect(new URI(TCPIPLinkDriver.SCHEME + host + ":" + port),
                Collections.<String, Object>emptyMap());
        final LinkChannel channel = channelFor((TCPIPLink) link);
        channel.setRemoteURI(remoteRootURI);
        outgoing.put(remoteRootURI, channel);
        if (((TCPIPLink) link).isClosed()) {
            // The connection died before its channel was registered, so its
            // close was not seen: report it now rather than hand out a dead
            // channel that the transport would keep for this peer.
            onClosed(link);
            throw new MALException("Connection to " + remoteRootURI + " closed on opening");
        }
        return channel;
    }

    @Override
    public void onFrame(final Link link, final ByteBuffer frame) {
        if (closed) {
            return;
        }
        try {
            channelFor((TCPIPLink) link).chain.inbound(link, frame);
        } catch (MALException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Could not process a frame from " + link.remote(), ex);
        }
    }

    @Override
    public void onClosed(final Link link) {
        final LinkChannel channel = byLink.remove(link);
        if (channel != null) {
            outgoing.values().remove(channel);
            channel.linkClosed();
        }
    }

    /**
     * Closes every connection and stops accepting.
     */
    void close() {
        closed = true;
        final List<LinkChannel> all = new ArrayList<LinkChannel>(byLink.values());
        try {
            driver.close();
        } catch (MALException ex) {
            LOGGER.log(Level.WARNING, "Error closing the TCP link driver", ex);
        }
        for (final LinkChannel channel : all) {
            channel.close();
        }
        byLink.clear();
        outgoing.clear();
    }

    /**
     * @return The number of open connections (for diagnostics and tests).
     */
    int connectionCount() {
        return byLink.size();
    }

    private LinkChannel channelFor(final TCPIPLink link) {
        return byLink.computeIfAbsent(link, l -> new LinkChannel(link));
    }

    /**
     * One TCP connection: its chain, and its face towards the generic
     * transport.
     */
    final class LinkChannel implements ReceptionHandler, ChainChannel {

        private final TCPIPLink link;
        private final Chain chain;
        private final ChainChannelSender sender = new ChainChannelSender(this);
        private final AtomicBoolean closedFlag = new AtomicBoolean(false);
        private final URI localRoot;
        private volatile String remoteURI;

        LinkChannel(final TCPIPLink link) {
            this.link = link;
            // The decode default for an omitted destination, fixed per
            // connection as the data transceiver computed it.
            this.localRoot = transport.localRootFor(link.localHostAddress());
            try {
                // The codec stage decodes each frame (the header; the body is
                // decoded lazily) and the delivery target hands the message to
                // the transport's own executor; neither blocks or runs consumer
                // code, so they run on the link's reader thread, as the message
                // poller did.
                this.chain = settings.applyTo(ChainBuilder.overLink(link, driver.capabilities()))
                        .stage(new CodecStage(this::decode))
                        .directDelivery()
                        .deliveringTo(this::deliver)
                        .build();
            } catch (MALException ex) {
                throw new IllegalStateException("Could not build the chain for " + link.remote(), ex);
            }
        }

        /**
         * Sends an already-encoded message: blocks while the connection's egress
         * is full (for at most the transport's admission timeout).
         */
        @Override
        public CompletableFuture<Void> send(final OutgoingMessageHolder<byte[]> holder)
                throws MALException {
            final MALMessage original = holder.getOriginalMessage();
            final MALMessageHeader header = (original != null) ? original.getHeader() : null;
            final Exchange exchange = chain.outbound(header, null);
            exchange.setBytes(ByteBuffer.wrap(holder.getEncodedMessage()));
            return chain.send(exchange, transport.admissionTimeoutMillis());
        }

        /**
         * Sends a message that the chain encodes, in its {@link CodecStage},
         * after the stages above encoding have run.
         */
        @Override
        public CompletableFuture<Void> send(final MALMessage message,
                final CodecStage.Encoding encoding) throws MALException {
            final Exchange exchange = chain.outbound(message.getHeader(), null);
            exchange.setAttr(CodecStage.ENCODING, encoding);
            return chain.send(exchange, transport.admissionTimeoutMillis());
        }

        /**
         * Decodes a received frame exactly as the transport always has. A frame
         * that cannot be decoded is reported as a communication error, which
         * closes the connection, as before.
         */
        private GENMessage decode(final byte[] packet, final Link source) {
            try {
                return transport.decodeMessage(new TCPIPPacketInfoHolder(packet,
                        link.remote(), localRoot));
            } catch (MALException | RuntimeException ex) {
                LOGGER.log(Level.WARNING, "Error decoding a message from " + link.remote(), ex);
                transport.communicationError(null, this);
                return null;
            }
        }

        /**
         * A message decoded by the chain (and, with ordering on, put back in
         * its flow's order): handed to the generic reception path.
         */
        private void deliver(final Exchange exchange) {
            transport.receive(this, new IncomingMessageHolder((GENMessage) exchange.body(), null));
        }

        /**
         * The connection closed (either side, or failed): tell the transport, as
         * the message poller did, so it drops the channel and notifies the
         * endpoints that the peer is gone.
         */
        void linkClosed() {
            if (closed) {
                close();
                return;
            }
            transport.closeConnection(remoteURI, this);
        }

        @Override
        public boolean isClosed() {
            return closedFlag.get() || link.isClosed();
        }

        @Override
        public String getRemoteURI() {
            return remoteURI;
        }

        @Override
        public void setRemoteURI(final String newURI) {
            this.remoteURI = newURI;
        }

        @Override
        public MessageSender getMessageSender() {
            return sender;
        }

        @Override
        public void close() {
            if (closedFlag.compareAndSet(false, true)) {
                chain.close();
            }
        }
    }
}

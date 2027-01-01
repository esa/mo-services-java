/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO MAL Java Implementation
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
package esa.mo.mal.impl.transport;

import esa.mo.mal.impl.transport.chain.Chain;
import esa.mo.mal.impl.transport.chain.ChainBuilder;
import esa.mo.mal.impl.transport.chain.ChainSettings;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;

/**
 * The channels of a transport whose links are duplex connections (for example
 * TCP): one {@link Chain} per connection, outgoing or accepted, so that the
 * replies to a peer that connected travel back over its connection. Each
 * received message is handed to the transport with the channel it arrived on,
 * which then becomes the channel to its sender.
 *
 * <p>
 * Each chain is the transport's {@link ChainSettings} (egress limits,
 * ordering) above a {@link CodecStage}. A connection's frames are decoded with
 * the decoder the binding gives for it; a frame that cannot be decoded closes
 * the connection, as the stream can no longer be trusted. The codec stage and
 * the delivery target neither block nor run consumer code, so a connection's
 * chain runs on its reader thread.
 */
public final class DuplexChannels implements InboundSink {

    private static final Logger LOGGER = Logger.getLogger(DuplexChannels.class.getName());

    /**
     * Decodes the frames received on one connection.
     */
    @FunctionalInterface
    public interface Decoder {

        /**
         * @param frame A received frame.
         * @return The message.
         * @throws MALException If the frame cannot be decoded.
         */
        TransportMessage decode(byte[] frame) throws MALException;
    }

    private final TransportContext transport;
    private final LinkDriver driver;
    private final ChainSettings settings;
    private final Function<Link, Decoder> decoders;
    private final Map<Link, LinkChannel> byLink = new ConcurrentHashMap<Link, LinkChannel>();
    private final Map<String, LinkChannel> outgoing = new ConcurrentHashMap<String, LinkChannel>();
    private volatile boolean closed;

    /**
     * @param transport The transport whose channels these are.
     * @param driver The link driver.
     * @param settings The chain settings (egress limits, ordering).
     * @param decoders Gives the decoder of each connection.
     */
    public DuplexChannels(final TransportContext transport, final LinkDriver driver,
            final ChainSettings settings, final Function<Link, Decoder> decoders) {
        this.transport = transport;
        this.driver = driver;
        this.settings = settings;
        this.decoders = decoders;
    }

    /**
     * Starts receiving from the driver (accepting connections, if it does).
     *
     * @throws MALException If the driver cannot start receiving.
     */
    public void start() throws MALException {
        driver.listen(this);
    }

    /**
     * Returns the open channel to a peer, connecting if there is none.
     *
     * @param remoteRootURI The peer's root URI.
     * @param linkAddress The address the driver connects to.
     * @return The channel.
     * @throws MALException If the driver cannot connect, or the connection
     * closed while opening.
     */
    public synchronized ChainChannel connect(final String remoteRootURI, final URI linkAddress)
            throws MALException {
        final LinkChannel existing = outgoing.get(remoteRootURI);
        if (existing != null && !existing.isClosed()) {
            return existing;
        }
        final Link link = driver.connect(linkAddress, Collections.<String, Object>emptyMap());
        final LinkChannel channel = channelFor(link);
        channel.openedTo = remoteRootURI;
        channel.setRemoteURI(remoteRootURI);
        outgoing.put(remoteRootURI, channel);
        if (link.isClosed()) {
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
            channelFor(link).chain.inbound(link, frame);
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
     * Stops receiving and closes every channel.
     */
    public void close() {
        closed = true;
        final List<LinkChannel> all = new ArrayList<LinkChannel>(byLink.values());
        try {
            driver.close();
        } catch (MALException ex) {
            LOGGER.log(Level.WARNING, "Error closing the link driver", ex);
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
    public int connectionCount() {
        return byLink.size();
    }

    private LinkChannel channelFor(final Link link) {
        return byLink.computeIfAbsent(link, LinkChannel::new);
    }

    /**
     * The chain over one connection.
     */
    private final class LinkChannel implements ChainChannel {

        private final Link link;
        private final Chain chain;
        private final Decoder decoder;
        private final AtomicBoolean closedFlag = new AtomicBoolean(false);
        private volatile String remoteURI;
        private volatile String openedTo;

        LinkChannel(final Link link) {
            this.link = link;
            this.decoder = decoders.apply(link);
            try {
                this.chain = settings.applyTo(ChainBuilder.overLink(link, driver.capabilities()))
                        .stage(settings.encoding(new CodecStage(this::decode)))
                        .directDelivery()
                        .deliveringTo(this::deliver)
                        .build();
            } catch (MALException ex) {
                throw new IllegalStateException("Could not build the chain for " + link.remote(), ex);
            }
        }

        @Override
        public CompletableFuture<Void> send(final MALMessage message,
                final CodecStage.Encoding encoding) throws MALException {
            // The message travels as the exchange's body, for a tap to show.
            final Exchange exchange = chain.outbound(message.getHeader(), message);
            exchange.setAttr(CodecStage.ENCODING, encoding);
            return chain.send(exchange, settings.admissionTimeoutMillis());
        }

        private TransportMessage decode(final byte[] frame, final Link source) {
            try {
                return decoder.decode(frame);
            } catch (MALException | RuntimeException ex) {
                UnreadableMessageLog.log(link.remote(), "its header", ex);
                transport.closeConnection(null, this);
                return null;
            }
        }

        private void deliver(final Exchange exchange) {
            transport.receive(this, (TransportMessage) exchange.body());
        }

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
        public String getOpenedTo() {
            return openedTo;
        }

        @Override
        public void setRemoteURI(final String newURI) {
            this.remoteURI = newURI;
        }

        @Override
        public void close() {
            if (closedFlag.compareAndSet(false, true)) {
                chain.close();
            }
        }
    }
}

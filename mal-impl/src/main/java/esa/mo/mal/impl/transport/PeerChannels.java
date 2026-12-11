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
 * The channels of a {@link ChainTransport} whose links are one-way: one inbound
 * {@link Chain} for the frames received on any of a driver's links, and one
 * outgoing chain per peer over a link from the driver. Each received message is
 * handed to the transport without a channel, so replies go out through a link
 * to the peer (as for RMI, ZMTP, Space Packets or files).
 *
 * <p>
 * Each chain is the transport's {@link ChainSettings} (egress limits,
 * ordering) above a {@link CodecStage}: the transport's encoding of a message
 * runs in the outgoing chain, and its decoding of a frame in the inbound
 * chain. The codec stage and the delivery target neither block nor run
 * consumer code, so the inbound chain runs on the driver's receiving thread.
 */
public final class PeerChannels implements InboundSink {

    private static final Logger LOGGER = Logger.getLogger(PeerChannels.class.getName());

    private final TransportContext transport;
    private final LinkDriver driver;
    private final ChainSettings settings;
    private final Chain inbound;
    private final Map<String, PeerChannel> outgoing = new ConcurrentHashMap<String, PeerChannel>();
    private volatile boolean closed;

    /**
     * @param transport The transport whose channels these are.
     * @param driver The link driver.
     * @param settings The chain settings (egress limits, ordering).
     * @param decoding Decodes a received frame into a message; returns null to
     * drop the frame (after reporting why) or when the frame does not complete
     * a message.
     * @throws MALException If the inbound chain cannot be built.
     */
    public PeerChannels(final TransportContext transport, final LinkDriver driver,
            final ChainSettings settings, final CodecStage.Decoding decoding) throws MALException {
        this.transport = transport;
        this.driver = driver;
        this.settings = settings;
        this.inbound = settings.applyTo(ChainBuilder.overLink(new ReceiveOnlyLink(driver),
                driver.capabilities()))
                .stage(settings.encoding(new CodecStage(decoding)))
                .directDelivery()
                .deliveringTo(this::deliver)
                .build();
    }

    /**
     * Starts receiving from the driver.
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
     * @return The channel.
     * @throws MALException If the driver cannot connect to the peer.
     */
    public synchronized ChainChannel connect(final String remoteRootURI) throws MALException {
        final PeerChannel existing = outgoing.get(remoteRootURI);
        if (existing != null && !existing.isClosed()) {
            return existing;
        }
        final Link link = driver.connect(new URI(remoteRootURI),
                Collections.<String, Object>emptyMap());
        final PeerChannel channel = new PeerChannel(link, remoteRootURI);
        outgoing.put(remoteRootURI, channel);
        return channel;
    }

    @Override
    public void onFrame(final Link link, final ByteBuffer frame) {
        if (closed) {
            return;
        }
        try {
            inbound.inbound(link, frame);
        } catch (MALException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Could not process a frame from " + link.remote(), ex);
        }
    }

    @Override
    public void onClosed(final Link link) {
        for (final PeerChannel channel : outgoing.values()) {
            if (channel.link == link) {
                outgoing.values().remove(channel);
                channel.close();
                transport.closeConnection(channel.getRemoteURI(), channel);
            }
        }
    }

    /**
     * A message decoded by the inbound chain: handed to the transport.
     */
    private void deliver(final Exchange exchange) {
        transport.receive(null, (TransportMessage) exchange.body());
    }

    /**
     * Stops receiving and closes every chain.
     */
    public void close() {
        closed = true;
        final List<PeerChannel> all = new ArrayList<PeerChannel>(outgoing.values());
        outgoing.clear();
        try {
            driver.close();
        } catch (MALException ex) {
            LOGGER.log(Level.WARNING, "Error closing the link driver", ex);
        }
        for (final PeerChannel channel : all) {
            channel.close();
        }
        inbound.close();
    }

    /**
     * The outgoing chain to one peer.
     */
    final class PeerChannel implements ChainChannel {

        private final Link link;
        private final Chain chain;
        private final AtomicBoolean closedFlag = new AtomicBoolean(false);
        private volatile String remoteURI;

        PeerChannel(final Link link, final String remoteURI) throws MALException {
            this.link = link;
            this.remoteURI = remoteURI;
            this.chain = settings.applyTo(ChainBuilder.overLink(link, driver.capabilities()))
                    .stage(settings.encoding(new CodecStage()))
                    .deliveringTo(x -> {
                        // Received packets enter the inbound chain, whatever
                        // link they arrive on.
                    })
                    .build();
        }

        /**
         * Sends a message that the chain encodes, in its {@link CodecStage},
         * after the stages above encoding have run.
         */
        @Override
        public CompletableFuture<Void> send(final MALMessage message,
                final CodecStage.Encoding encoding) throws MALException {
            // The message travels as the exchange's body, for a tap to show.
            final Exchange exchange = chain.outbound(message.getHeader(), message);
            exchange.setAttr(CodecStage.ENCODING, encoding);
            return chain.send(exchange, settings.admissionTimeoutMillis());
        }

        @Override
        public boolean isClosed() {
            return closedFlag.get();
        }

        @Override
        public String getRemoteURI() {
            return remoteURI;
        }

        @Override
        public void setRemoteURI(final String uri) {
            this.remoteURI = uri;
        }

        @Override
        public void close() {
            if (closedFlag.compareAndSet(false, true)) {
                chain.close();
                link.close();
            }
        }
    }

    /**
     * The link the inbound chain is built over: received packets name their
     * own link, so this one only stands for the driver and sends nothing.
     */
    private static final class ReceiveOnlyLink implements Link {

        private final URI remote;

        ReceiveOnlyLink(final LinkDriver driver) {
            this.remote = new URI(driver.protocol() + ":inbound");
        }

        @Override
        public void send(final ByteBuffer frame) throws MALException {
            throw new MALException("The inbound chain does not send");
        }

        @Override
        public URI remote() {
            return remote;
        }

        @Override
        public void close() {
            // nothing to release
        }
    }
}

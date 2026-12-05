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

import esa.mo.mal.impl.transport.chain.Chain;
import esa.mo.mal.impl.transport.chain.ChainBuilder;
import esa.mo.mal.impl.transport.chain.ChainSettings;
import esa.mo.mal.transport.gen.GENMessage;
import esa.mo.mal.transport.gen.PacketToString;
import esa.mo.mal.transport.gen.receivers.IncomingMessageHolder;
import esa.mo.mal.transport.gen.sending.ChainChannel;
import esa.mo.mal.transport.gen.sending.ChainChannelSender;
import esa.mo.mal.transport.gen.sending.CodecStage;
import esa.mo.mal.transport.gen.sending.MessageSender;
import esa.mo.mal.transport.gen.sending.OutgoingMessageHolder;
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
 * Channel management for {@link ZMTPTransport}'s chain mode: one inbound
 * {@link Chain} over the driver's receive-only link (the ROUTER socket), and
 * one outgoing chain per peer (a DEALER socket).
 *
 * <p>
 * It replaces the transport's point-to-point socket plumbing (the receiving
 * thread, the per-peer senders and their FIFO sender threads) while the
 * transport keeps its MAL-facing behaviour. Bytes are still produced by the
 * transport's {@code encodeMessage} and parsed by its {@code decodeMessage}, so
 * the wire is unchanged. Multicast reception, if configured, is unaffected.
 *
 * <p>
 * As before, inbound messages are handed to the transport without a reception
 * handler, and replies go out through a link to the peer.
 */
final class ZMTPChainChannels implements InboundSink {

    private static final Logger LOGGER = Logger.getLogger(ZMTPChainChannels.class.getName());

    private final ZMTPTransport transport;
    private final ZMTPLinkDriver driver;
    private final ChainSettings settings;
    private final Chain inbound;
    private final Map<String, PeerChannel> outgoing = new ConcurrentHashMap<String, PeerChannel>();
    private volatile boolean closed;

    /**
     * @param transport The transport whose channels these are.
     * @param driver The opened driver (its registry exists).
     * @param settings The chain-mode settings (egress limits).
     */
    ZMTPChainChannels(final ZMTPTransport transport, final ZMTPLinkDriver driver,
            final ChainSettings settings) throws MALException {
        this.transport = transport;
        this.driver = driver;
        this.settings = settings;
        // The codec stage decodes each frame and the delivery target hands the
        // message to the transport's executor; neither blocks or runs consumer
        // code, so they run on the receiving thread, as the channel destination
        // did. With ordering on, the ordering stage restores each flow's order
        // between the two.
        this.inbound = settings.applyTo(ChainBuilder.overLink(driver.inboundLink(),
                driver.capabilities()))
                .stage(new CodecStage(this::decode))
                .directDelivery()
                .deliveringTo(this::deliver)
                .build();
    }

    /**
     * Binds the receiving socket, so peers can reach this transport.
     */
    void start() throws MALException {
        driver.listen(this);
    }

    /**
     * Returns the open channel to a peer, looking it up if there is none.
     *
     * @param remoteRootURI The peer's root URI, a {@code malzmtp://} URI.
     */
    synchronized PeerChannel connect(final String remoteRootURI) throws MALException {
        final PeerChannel existing = outgoing.get(remoteRootURI);
        if (existing != null && !existing.isClosed()) {
            return existing;
        }
        final Link link = driver.connect(new URI(remoteRootURI),
                Collections.<String, Object>emptyMap());
        final PeerChannel channel = new PeerChannel(link);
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
            LOGGER.log(Level.WARNING, "Could not process a ZMTP frame", ex);
        }
    }

    /**
     * A message decoded by the inbound chain: handed to the generic reception
     * path as the channel destination did.
     */
    private void deliver(final Exchange exchange) {
        final ByteBuffer bytes = exchange.bytes();
        final byte[] packet = new byte[bytes.remaining()];
        bytes.duplicate().get(packet);
        transport.receive(null, new IncomingMessageHolder((GENMessage) exchange.body(),
                new PacketToString(packet)));
    }

    /**
     * Decodes a received frame as the channel destination did; a frame that
     * cannot be decoded is logged and dropped.
     */
    private GENMessage decode(final byte[] packet, final Link source) {
        try {
            return transport.decodeMessage(packet);
        } catch (MALException | RuntimeException ex) {
            LOGGER.log(Level.SEVERE, "Error decoding a ZMTP message", ex);
            return null;
        }
    }

    /**
     * Stops receiving and closes every chain.
     */
    void close() {
        closed = true;
        final List<PeerChannel> all = new ArrayList<PeerChannel>(outgoing.values());
        outgoing.clear();
        driver.close();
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
        private final ChainChannelSender sender = new ChainChannelSender(this);
        private final AtomicBoolean closedFlag = new AtomicBoolean(false);

        PeerChannel(final Link link) throws MALException {
            this.link = link;
            this.chain = settings.applyTo(ChainBuilder.overLink(link, driver.capabilities()))
                    .stage(new CodecStage())
                    .deliveringTo(x -> {
                        // DEALER links are send-only here: nothing arrives on them.
                    })
                    .build();
        }

        /**
         * @return The sender the generic transport registers for this peer.
         */
        MessageSender<byte[]> sender() {
            return sender;
        }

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

        @Override
        public boolean isClosed() {
            return closedFlag.get();
        }

        @Override
        public void close() {
            if (closedFlag.compareAndSet(false, true)) {
                chain.close();
                link.close();
            }
        }
    }
}

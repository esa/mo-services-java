/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO HTTP Transport Framework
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
package esa.mo.mal.transport.http;

import esa.mo.mal.impl.transport.ChainChannel;
import esa.mo.mal.impl.transport.CodecStage;
import esa.mo.mal.impl.transport.TransportContext;
import esa.mo.mal.impl.transport.TransportMessage;
import esa.mo.mal.impl.transport.chain.Chain;
import esa.mo.mal.impl.transport.chain.ChainBuilder;
import esa.mo.mal.impl.transport.chain.ChainSettings;
import esa.mo.mal.transport.http.sending.HTTPMessageSender;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;

/**
 * The channels of an {@link HTTPBinding}: one outgoing {@link Chain} per
 * peer, over an {@link HTTPLink}, and one inbound chain for every message the
 * transport receives.
 *
 * <p>
 * The outgoing chain gives HTTP traffic the bounded, prioritised egress of the
 * other transports. The bytes are still produced by the transport's
 * {@code encodeMessage}, and the link sends them with the transport's existing
 * HTTP sender for the configured binding mode, which maps the MAL header to
 * HTTP headers and a status code, and writes a reply to the request's open
 * HTTP response. The link reads the MAL message from the exchange it is given
 * with each frame ({@link Link#send(ByteBuffer, Exchange)}).
 *
 * <p>
 * Each message is its own HTTP request, on its own connection, and the HTTP
 * server reads requests on parallel threads, so messages can arrive in an
 * order other than the one they were sent in. The transport's HTTP server
 * decodes each received message and passes it to the inbound chain, whose
 * ordering stage (when ordering is on) restores each flow's order.
 */
final class HTTPChainChannels {

    /**
     * HTTP keeps message boundaries and reports a failed request. Requests to
     * a peer are written one at a time, in queue order, but each is its own
     * HTTP exchange, so arrival order is not claimed.
     */
    static final CapabilitySet CAPABILITIES = CapabilitySet.of(Capability.RELIABLE,
            Capability.FRAMED);

    private final HTTPBinding binding;
    private final ChainSettings settings;
    private final Map<String, PeerChannel> outgoing = new ConcurrentHashMap<>();
    private final Link inboundLink = new ReceiveOnlyLink();
    private final Chain inbound;

    /**
     * @param binding The binding whose channels these are.
     * @param transport The transport the binding is part of.
     * @param settings The chain-mode settings (egress limits, ordering).
     * @throws MALException If the inbound chain cannot be built.
     */
    HTTPChainChannels(final HTTPBinding binding, final TransportContext transport,
            final ChainSettings settings)
            throws MALException {
        this.binding = binding;
        this.settings = settings;
        // The messages arrive decoded, so the codec stage passes them through.
        this.inbound = settings.applyTo(ChainBuilder.overLink(inboundLink, CAPABILITIES))
                .stage(settings.encoding(new CodecStage()))
                .directDelivery()
                .deliveringTo(x -> transport.receive(null, (TransportMessage) x.body()))
                .build();
    }

    /**
     * Passes a received message up the inbound chain to the transport.
     *
     * @param message The decoded message.
     * @throws MALException If a stage fails on the message.
     */
    void received(final TransportMessage message) throws MALException {
        inbound.inbound(inboundLink, message.getHeader(), message);
    }

    /**
     * Returns the open channel to a peer, creating it if there is none.
     *
     * @param remoteRootURI The peer's root URI.
     */
    synchronized PeerChannel connect(final String remoteRootURI) throws MALException {
        final PeerChannel existing = outgoing.get(remoteRootURI);
        if (existing != null && !existing.isClosed()) {
            return existing;
        }
        final PeerChannel channel = new PeerChannel(new HTTPLink(new URI(remoteRootURI),
                binding.createHttpMessageSender()), remoteRootURI);
        outgoing.put(remoteRootURI, channel);
        return channel;
    }

    /**
     * Closes every chain.
     */
    void close() {
        final List<PeerChannel> all = new ArrayList<>(outgoing.values());
        outgoing.clear();
        for (final PeerChannel channel : all) {
            channel.close();
        }
        inbound.close();
    }

    /**
     * A link that sends each message with the transport's HTTP sender, which
     * needs the MAL message as well as its encoded bytes.
     */
    static final class HTTPLink implements Link {

        private final URI remote;
        private final HTTPMessageSender sender;

        HTTPLink(final URI remote, final HTTPMessageSender sender) {
            this.remote = remote;
            this.sender = sender;
        }

        @Override
        public void send(final ByteBuffer frame) throws MALException {
            throw new MALException("An HTTP link needs the MAL message of each frame");
        }

        @Override
        public void send(final ByteBuffer frame, final Exchange exchange) throws MALException {
            final Object body = (exchange != null) ? exchange.body() : null;
            if (!(body instanceof MALMessage)) {
                throw new MALException("An HTTP link needs the MAL message of each frame");
            }
            final MALMessage message = (MALMessage) body;
            final MALMessageHeader header = message.getHeader();
            final byte[] bytes = new byte[frame.remaining()];
            frame.duplicate().get(bytes);
            // The sender maps the header to HTTP headers, so the order
            // sequence, removed from the header once the body was encoded,
            // goes back into it while the request is written.
            final UShort sequence = exchange.attr(CodecStage.ORDER_SEQ);
            if (sequence != null && header.getSupplements() != null) {
                OrderSeq.write(header.getSupplements(), sequence);
            }
            try {
                sender.sendEncodedMessage(message, bytes);
            } catch (IOException ex) {
                throw new MALException("HTTP send to " + header.getTo() + " failed", ex);
            } finally {
                if (sequence != null) {
                    OrderSeq.remove(header.getSupplements());
                }
            }
        }

        @Override
        public URI remote() {
            return remote;
        }

        @Override
        public void close() {
            sender.close();
        }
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
            this.chain = settings.applyTo(ChainBuilder.overLink(link, CAPABILITIES))
                    .stage(settings.encoding(new CodecStage()))
                    .deliveringTo(x -> {
                        // Outgoing only: received messages enter the inbound
                        // chain.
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
            // The message travels as the exchange's body, for the HTTP link.
            final Exchange exchange = chain.outbound(message.getHeader(), message);
            exchange.setAttr(CodecStage.ENCODING, encoding);
            return chain.send(exchange, binding.admissionTimeoutMillis());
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
     * The link the inbound chain is built over: it stands for the
     * transport's HTTP server and sends nothing.
     */
    private static final class ReceiveOnlyLink implements Link {

        private final URI remote = new URI("http:inbound");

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

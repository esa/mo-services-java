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

import esa.mo.mal.impl.transport.chain.Chain;
import esa.mo.mal.impl.transport.chain.ChainBuilder;
import esa.mo.mal.impl.transport.chain.ChainSettings;
import esa.mo.mal.transport.gen.sending.ChainChannel;
import esa.mo.mal.transport.gen.sending.ChainChannelSender;
import esa.mo.mal.transport.gen.sending.EncodeStage;
import esa.mo.mal.transport.gen.sending.MessageSender;
import esa.mo.mal.transport.gen.sending.OutgoingMessageHolder;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Link;

/**
 * Channel management for {@link HTTPTransport}'s chain mode: one outgoing
 * {@link Chain} per peer, over an {@link HTTPLink}.
 *
 * <p>
 * The chain gives HTTP traffic the bounded, prioritised egress of the other
 * transports. The bytes are still produced by the transport's
 * {@code encodeMessage}, and the link sends them with the transport's existing
 * HTTP sender for the configured binding mode, which maps the MAL header to
 * HTTP headers and a status code, and writes a reply to the request's open
 * HTTP response; so the wire is unchanged. The link reads the MAL message from
 * the exchange it is given with each frame
 * ({@link Link#send(ByteBuffer, Exchange)}). Reception is the transport's HTTP
 * server, unchanged.
 */
final class HTTPChainChannels {

    /**
     * HTTP keeps message boundaries and reports a failed request. Requests to
     * a peer are written one at a time, in queue order, but each is its own
     * HTTP exchange, so arrival order is not claimed.
     */
    static final CapabilitySet CAPABILITIES = CapabilitySet.of(Capability.RELIABLE,
            Capability.FRAMED);

    private final HTTPTransport transport;
    private final ChainSettings settings;
    private final Map<String, PeerChannel> outgoing = new ConcurrentHashMap<>();

    /**
     * @param transport The transport whose channels these are.
     * @param settings The chain-mode settings (egress limits).
     */
    HTTPChainChannels(final HTTPTransport transport, final ChainSettings settings) {
        this.transport = transport;
        this.settings = settings;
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
                transport.createHttpMessageSender()));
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
    }

    /**
     * A link that sends each message with the transport's HTTP sender, which
     * needs the MAL message as well as its encoded bytes.
     */
    static final class HTTPLink implements Link {

        private final URI remote;
        private final MessageSender<byte[]> sender;

        HTTPLink(final URI remote, final MessageSender<byte[]> sender) {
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
            try {
                // The result timeout is not used: the chain reports the outcome.
                sender.sendEncodedMessage(new OutgoingMessageHolder<byte[]>(0, TimeUnit.MILLISECONDS,
                        remote.getValue(), header.getTo().getValue(), null, true, message, bytes));
            } catch (IOException ex) {
                throw new MALException("HTTP send to " + header.getTo() + " failed", ex);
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
        private final ChainChannelSender sender = new ChainChannelSender(this);
        private final AtomicBoolean closedFlag = new AtomicBoolean(false);

        PeerChannel(final Link link) throws MALException {
            this.link = link;
            this.chain = settings.applyTo(ChainBuilder.overLink(link, CAPABILITIES))
                    .stage(new EncodeStage())
                    .deliveringTo(x -> {
                        // Outgoing only: replies arrive through the HTTP server.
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
            // The message travels as the exchange's body, for the HTTP link.
            final Exchange exchange = chain.outbound(header, original);
            exchange.setBytes(ByteBuffer.wrap(holder.getEncodedMessage()));
            return chain.send(exchange, transport.admissionTimeoutMillis());
        }

        /**
         * Sends a message that the chain encodes, in its {@link EncodeStage},
         * after the stages above encoding have run.
         */
        @Override
        public CompletableFuture<Void> send(final MALMessage message,
                final EncodeStage.Encoding encoding) throws MALException {
            // The message travels as the exchange's body, for the HTTP link.
            final Exchange exchange = chain.outbound(message.getHeader(), message);
            exchange.setAttr(EncodeStage.ENCODING, encoding);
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

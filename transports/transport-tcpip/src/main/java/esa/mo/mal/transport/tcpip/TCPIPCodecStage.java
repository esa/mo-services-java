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

import esa.mo.mal.encoder.tcpip.TCPIPFixedBinaryDecoder;
import esa.mo.mal.transport.gen.BodyEncoding;
import esa.mo.mal.transport.gen.body.LazyMessageBody;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.encoding.MALElementInputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.ConcurrencyClass;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.Outbound;
import org.ccsds.moims.mo.mal.transport.chain.Stage;

/**
 * The MAL TCP/IP binding's message codec as a chain {@link Stage}: encodes a
 * {@link TCPIPMessage} to a binding frame on the way down, and decodes a frame
 * back to a {@link TCPIPMessage} on the way up.
 *
 * <p>
 * It deliberately <em>reuses</em> the binding's own encoder and decoder
 * ({@link TCPIPMessage#encodeMessage}, {@link TCPIPMessageHeader#decode}, the
 * body selected by the header's encoding identifier) rather than
 * re-implementing them, so the bytes are produced by the same spec-tested code
 * as the existing {@code TCPIPTransport}.
 *
 * <p>
 * <b>Connection-derived addresses.</b> The binding may omit the from/to URIs
 * from the header; the receiver then takes them from the connection. On the way
 * up this stage reads the peer's address from the exchange's {@link Link}, and
 * the local address either from a configured root (the address this side
 * advertises) or, failing that, from the TCP connection itself.
 *
 * <p>
 * The stage holds only immutable configuration and a thread-safe decoder cache,
 * so it is {@code SHARED_READ_ONLY}.
 */
public final class TCPIPCodecStage implements Stage {

    private final MALElementStreamFactory bodyFactory;
    private final BodyEncoding bodyEncoding;
    private final Map<?, ?> qosProperties;
    private final char serviceDelim;
    private final String localRoot;
    private final Map<BodyEncoding, MALElementStreamFactory> decoders
            = new ConcurrentHashMap<BodyEncoding, MALElementStreamFactory>();

    /**
     * @param bodyFactory The stream factory for outgoing bodies. Must not be
     * null.
     * @param qosProperties The QoS properties given to decoded messages and to
     * decoder factories created on demand; may be null.
     * @param serviceDelim The binding's service delimiter.
     * @param localRoot The {@code maltcp://host:port} this side advertises, used
     * as the default destination of received messages; null to use the local
     * address of the TCP connection.
     */
    public TCPIPCodecStage(final MALElementStreamFactory bodyFactory, final Map<?, ?> qosProperties,
            final char serviceDelim, final String localRoot) {
        if (bodyFactory == null) {
            throw new IllegalArgumentException("bodyFactory must not be null");
        }
        this.bodyFactory = bodyFactory;
        this.bodyEncoding = BodyEncoding.of(bodyFactory);
        this.qosProperties = qosProperties;
        this.serviceDelim = serviceDelim;
        this.localRoot = localRoot;
    }

    @Override
    public ConcurrencyClass concurrency() {
        return ConcurrencyClass.SHARED_READ_ONLY;
    }

    @Override
    public CapabilitySet requires() {
        return CapabilitySet.of(Capability.FRAMED);
    }

    @Override
    public CapabilitySet provides() {
        return CapabilitySet.EMPTY;
    }

    @Override
    public void outbound(final Exchange exchange, final Outbound next) throws MALException {
        final Object body = exchange.body();
        if (!(body instanceof TCPIPMessage)) {
            throw new MALException("TCPIPCodecStage expects a TCPIPMessage body, got "
                    + ((body == null) ? "null" : body.getClass().getName()));
        }
        final TCPIPMessage message = (TCPIPMessage) body;
        // The supplements written by stages above (priority, orderSeq) are the
        // exchange header's; they reach the wire only if that is the header
        // being encoded.
        if (message.getHeader() != exchange.header()) {
            throw new MALException("The exchange header must be the message's own header");
        }
        final TCPIPMessageHeader header = (TCPIPMessageHeader) message.getHeader();
        if (bodyEncoding != null && header.getEncodingId() != bodyEncoding.getId()) {
            throw new MALException("Header names body encoding " + header.getEncodingId()
                    + " but bodies are encoded as " + bodyEncoding + " (" + bodyEncoding.getId()
                    + "); the receiver could not decode it");
        }
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        message.encodeMessage(bodyFactory, out);
        exchange.setBytes(ByteBuffer.wrap(out.toByteArray()));
        exchange.setBody(null);
        next.forward(exchange);
    }

    @Override
    public void inbound(final Exchange exchange, final Inbound next) throws MALException {
        final Link link = exchange.link();
        final String delim = String.valueOf(serviceDelim);
        final String from = withDelim(remoteRoot(link), delim);
        final String to = withDelim(localRoot(link), delim);

        final byte[] packet = toArray(exchange.bytes());
        final TCPIPMessageHeader header = new TCPIPMessageHeader(new Identifier(from),
                new Identifier(to)).decode(new TCPIPFixedBinaryDecoder(packet, 0));
        final int offset = header.getDecodedHeaderOffset();
        final int total = header.getTotalLength();
        if (total != packet.length || offset < 0 || offset > total) {
            throw new MALException("Inconsistent TCP frame: length field " + total
                    + ", frame " + packet.length + " bytes, header ends at " + offset);
        }

        final MALElementStreamFactory factory = decoderFor(header.getEncodingId());
        final MALElementInputStream in = factory.createInputStream(
                new ByteArrayInputStream(Arrays.copyOfRange(packet, offset, total)));
        final LazyMessageBody body = LazyMessageBody.createMessageBody(header, factory, in);

        exchange.setHeader(header);
        exchange.setBody(new TCPIPMessage(header, body, factory, qosProperties));
        exchange.setBytes(null);
        next.deliver(exchange);
    }

    /**
     * Selects the body decoder named by the header, as {@code TCPIPTransport}
     * does: this stage's own factory for its own encoding (or for every body if
     * its encoding has no identifier), otherwise a factory of the named class.
     */
    private MALElementStreamFactory decoderFor(final int encodingId) throws MALException {
        if (bodyEncoding == null) {
            return bodyFactory;
        }
        final BodyEncoding received = BodyEncoding.ofId(encodingId);
        if (received == null) {
            // TODO: return a BAD_ENCODING error to the sender, as TCPIPTransport
            // does, once stages can originate frames (StageContext).
            throw new MALException("Unknown body encoding identifier: " + encodingId);
        }
        if (received == bodyEncoding) {
            return bodyFactory;
        }
        MALElementStreamFactory factory = decoders.get(received);
        if (factory == null) {
            factory = MALElementStreamFactory.newFactoryForClass(received.getFactoryClassName(),
                    qosProperties);
            final MALElementStreamFactory existing = decoders.putIfAbsent(received, factory);
            if (existing != null) {
                factory = existing;
            }
        }
        return factory;
    }

    private static String remoteRoot(final Link link) throws MALException {
        if (link == null || link.remote() == null) {
            throw new MALException("A received TCP frame must record the link it arrived on");
        }
        return link.remote().getValue();
    }

    private String localRoot(final Link link) throws MALException {
        if (localRoot != null) {
            return localRoot;
        }
        if (link instanceof TCPIPLink) {
            return ((TCPIPLink) link).local().getValue();
        }
        throw new MALException("No local root configured and the link is not a TCP link");
    }

    private static String withDelim(final String uri, final String delim) {
        return uri.endsWith(delim) ? uri : uri + delim;
    }

    private static byte[] toArray(final ByteBuffer frame) {
        if (frame.hasArray() && frame.arrayOffset() == 0 && frame.position() == 0
                && frame.remaining() == frame.array().length) {
            return frame.array();
        }
        final byte[] copy = new byte[frame.remaining()];
        frame.duplicate().get(copy);
        return copy;
    }
}

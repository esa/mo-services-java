/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Generic Transport Framework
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

import java.nio.ByteBuffer;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.chain.Attr;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.ConcurrencyClass;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;
import org.ccsds.moims.mo.mal.transport.chain.Outbound;
import org.ccsds.moims.mo.mal.transport.chain.Stage;

/**
 * The stage that turns MAL messages into the transport's bytes and back, with
 * the transport's own encoder and decoder, so that the stages above it (such
 * as ordering) work on messages rather than bytes.
 *
 * <p>
 * <b>Outbound:</b> the encoder is attached to each outgoing exchange under
 * {@link #ENCODING}; the message may also be the exchange's body, for a link
 * that needs it (for example HTTP). An exchange that already has its bytes
 * passes through unchanged. Once a message is encoded, its order sequence
 * (written by an ordering stage above) is removed from its header again, so
 * that the sender's application does not see it, and is kept on the exchange
 * under {@link #ORDER_SEQ} for a link that writes the header itself.
 *
 * <p>
 * <b>Inbound:</b> with a {@link Decoding}, each received frame is decoded into
 * a message, which becomes the exchange's body, and its header the exchange's
 * header. A frame the decoding rejects (returns null for) is dropped; the
 * decoding reports it. Without a decoding, and for a message its link has
 * already decoded, received exchanges pass through.
 */
public final class CodecStage implements Stage {

    /**
     * Encodes one message with the transport's encoder.
     */
    @FunctionalInterface
    public interface Encoding {

        /**
         * @return The message's bytes, as the transport sends them.
         * @throws MALException If the message cannot be encoded.
         */
        byte[] encode() throws MALException;
    }

    /**
     * Decodes one received frame with the transport's decoder.
     */
    @FunctionalInterface
    public interface Decoding {

        /**
         * @param frame The received bytes.
         * @param source The link the frame arrived on.
         * @return The message, or null to drop the frame (after reporting why).
         */
        TransportMessage decode(byte[] frame, Link source);
    }

    /**
     * The key under which an outgoing exchange carries its encoding.
     */
    public static final Attr<Encoding> ENCODING = Attr.of("encoding");

    /**
     * The key under which an encoded outgoing exchange keeps the order sequence
     * removed from its header, for a link that maps the header to its own
     * protocol (for example HTTP headers) when it sends the frame.
     */
    public static final Attr<UShort> ORDER_SEQ = Attr.of("orderSeq");

    private final Decoding decoding;

    /**
     * A codec stage that encodes outgoing messages and passes received frames
     * through undecoded.
     */
    public CodecStage() {
        this(null);
    }

    /**
     * @param decoding Decodes received frames; null to pass them through.
     */
    public CodecStage(final Decoding decoding) {
        this.decoding = decoding;
    }

    @Override
    public ConcurrencyClass concurrency() {
        return ConcurrencyClass.STATELESS;
    }

    @Override
    public CapabilitySet requires() {
        return CapabilitySet.EMPTY;
    }

    @Override
    public CapabilitySet provides() {
        return CapabilitySet.EMPTY;
    }

    @Override
    public void outbound(final Exchange exchange, final Outbound next) throws MALException {
        final Encoding encoding = exchange.attr(ENCODING);
        if (encoding != null && exchange.bytes() == null) {
            exchange.setBytes(ByteBuffer.wrap(encoding.encode()));
            exchange.setAttr(ENCODING, null);
            // The order sequence is the chain's own, written for the bytes
            // only: the sender's application does not see it in its message.
            final UShort sequence = OrderSeq.read(exchange.supplements());
            if (sequence != null) {
                OrderSeq.remove(exchange.supplements());
                exchange.setAttr(ORDER_SEQ, sequence);
            }
        }
        if (exchange.bytes() == null) {
            throw new MALException("An outgoing message reached the link unencoded");
        }
        next.forward(exchange);
    }

    @Override
    public void inbound(final Exchange exchange, final Inbound next) throws MALException {
        if (decoding != null && exchange.body() == null && exchange.bytes() != null) {
            final ByteBuffer bytes = exchange.bytes();
            final byte[] frame = new byte[bytes.remaining()];
            bytes.duplicate().get(frame);
            final TransportMessage message = decoding.decode(frame, exchange.link());
            if (message == null) {
                return; // dropped; the decoding reported it
            }
            exchange.setHeader(message.getHeader());
            exchange.setBody(message);
        }
        next.deliver(exchange);
    }
}

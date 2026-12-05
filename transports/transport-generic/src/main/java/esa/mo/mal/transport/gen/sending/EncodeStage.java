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
package esa.mo.mal.transport.gen.sending;

import java.nio.ByteBuffer;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.chain.Attr;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.ConcurrencyClass;
import org.ccsds.moims.mo.mal.transport.chain.Downlink;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Stage;
import org.ccsds.moims.mo.mal.transport.chain.Uplink;

/**
 * The stage that encodes an outgoing MAL message into the transport's bytes,
 * with the transport's own encoder, so that the stages above it (such as
 * ordering) work on the message before it is encoded. The encoder is attached
 * to each exchange under {@link #ENCODING}; the message stays the exchange's
 * body, for a link that also needs it (for example HTTP). An exchange that
 * already has its bytes passes through unchanged, and so does every inbound
 * exchange: received bytes are decoded by the transport, after the chain.
 */
public final class EncodeStage implements Stage {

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
     * The key under which an outgoing exchange carries its encoding.
     */
    public static final Attr<Encoding> ENCODING = Attr.of("encoding");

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
    public void down(final Exchange exchange, final Downlink next) throws MALException {
        final Encoding encoding = exchange.attr(ENCODING);
        if (encoding != null && exchange.bytes() == null) {
            exchange.setBytes(ByteBuffer.wrap(encoding.encode()));
            exchange.setAttr(ENCODING, null);
        }
        if (exchange.bytes() == null) {
            throw new MALException("An outgoing message reached the link unencoded");
        }
        next.forward(exchange);
    }

    @Override
    public void up(final Exchange exchange, final Uplink next) throws MALException {
        next.deliver(exchange);
    }
}

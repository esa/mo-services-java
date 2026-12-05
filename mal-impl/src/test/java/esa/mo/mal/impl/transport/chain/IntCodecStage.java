/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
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
package esa.mo.mal.impl.transport.chain;

import java.nio.ByteBuffer;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.ConcurrencyClass;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import org.ccsds.moims.mo.mal.transport.chain.Outbound;
import org.ccsds.moims.mo.mal.transport.chain.Stage;

/**
 * A STATELESS test codec: an Integer body to four bytes on the way down, and
 * back to an Integer on the way up, so a chain has real bytes to hand the link.
 */
final class IntCodecStage implements Stage {

    @Override
    public ConcurrencyClass concurrency() {
        return ConcurrencyClass.STATELESS;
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
        final ByteBuffer buffer = ByteBuffer.allocate(4);
        buffer.putInt((Integer) exchange.body());
        buffer.flip();
        exchange.setBytes(buffer);
        exchange.setBody(null);
        next.forward(exchange);
    }

    @Override
    public void inbound(final Exchange exchange, final Inbound next) throws MALException {
        exchange.setBody(Integer.valueOf(exchange.bytes().getInt()));
        exchange.setBytes(null);
        next.deliver(exchange);
    }
}

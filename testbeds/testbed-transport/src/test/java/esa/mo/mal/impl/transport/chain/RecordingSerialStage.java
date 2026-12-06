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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.ConcurrencyClass;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import org.ccsds.moims.mo.mal.transport.chain.Outbound;
import org.ccsds.moims.mo.mal.transport.chain.Stage;

/**
 * A CHANNEL_SERIAL test stage that records, per direction, the order in which it
 * sees Integer bodies and whether it is ever entered by two threads at once.
 * Used to assert that the scheduler serializes a CHANNEL_SERIAL stage and feeds
 * it messages in ticket order.
 */
final class RecordingSerialStage implements Stage {

    final List<Integer> downSeen = Collections.synchronizedList(new ArrayList<Integer>());
    final List<Integer> upSeen = Collections.synchronizedList(new ArrayList<Integer>());
    final AtomicInteger downOverlaps = new AtomicInteger(0);
    final AtomicInteger upOverlaps = new AtomicInteger(0);

    private final AtomicInteger downInFlight = new AtomicInteger(0);
    private final AtomicInteger upInFlight = new AtomicInteger(0);

    @Override
    public ConcurrencyClass concurrency() {
        return ConcurrencyClass.CHANNEL_SERIAL;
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
        if (downInFlight.incrementAndGet() != 1) {
            downOverlaps.incrementAndGet();
        }
        downSeen.add((Integer) exchange.body());
        downInFlight.decrementAndGet();
        next.forward(exchange);
    }

    @Override
    public void inbound(final Exchange exchange, final Inbound next) throws MALException {
        if (upInFlight.incrementAndGet() != 1) {
            upOverlaps.incrementAndGet();
        }
        upSeen.add((Integer) exchange.body());
        upInFlight.decrementAndGet();
        next.deliver(exchange);
    }
}

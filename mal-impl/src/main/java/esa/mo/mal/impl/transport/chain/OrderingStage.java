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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.ConcurrencyClass;
import org.ccsds.moims.mo.mal.transport.chain.Downlink;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;
import org.ccsds.moims.mo.mal.transport.chain.Stage;
import org.ccsds.moims.mo.mal.transport.chain.Uplink;

/**
 * Transport-agnostic ordering: on the way down it stamps a per-{@link Flow}
 * {@link OrderSeq} into the header supplements; on the way up it reorders per
 * flow by that sequence before delivery. It is {@code CHANNEL_SERIAL} because it
 * holds per-flow counters (send) and per-flow reorder buffers (receive).
 *
 * <p>
 * Down and up touch disjoint state (send counters vs receive buffers) and are
 * guarded by separate locks, so the two directions never block each other and
 * the stage is safe even if driven without the scheduler. With the scheduler
 * (the intended case) each direction is already serialised in ticket order, so
 * the stamping order on the way down matches send order.
 *
 * <p>
 * A gap that never fills (a lost message on an unreliable link) leaves its
 * successors buffered — ordered delivery over a lossy link therefore needs a
 * reliability stage below to fill the gap; over a reliable link there are no
 * gaps.
 */
public final class OrderingStage implements Stage {

    private final Object sendLock = new Object();
    private final Object recvLock = new Object();
    private final Map<Flow, Long> sendCounters = new HashMap<Flow, Long>();
    private final Map<Flow, ReorderBuffer> recvBuffers = new HashMap<Flow, ReorderBuffer>();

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
        return CapabilitySet.of(Capability.ORDERED);
    }

    @Override
    public void down(final Exchange exchange, final Downlink next) throws MALException {
        final Flow flow = Flow.of(exchange.header());
        synchronized (sendLock) {
            final Long current = sendCounters.get(flow);
            final long counter = (current != null) ? current.longValue() : 0L;
            OrderSeq.write(exchange.supplements(), OrderSeq.wrap(counter));
            sendCounters.put(flow, Long.valueOf(counter + 1));
        }
        next.forward(exchange);
    }

    @Override
    public void up(final Exchange exchange, final Uplink next) throws MALException {
        final UShort seq = OrderSeq.read(exchange.supplements());
        if (seq == null) {
            // Not an ordered message; pass straight through.
            next.deliver(exchange);
            return;
        }
        final Flow flow = Flow.of(exchange.header());
        // Collect the now-deliverable run under the lock, deliver outside it so a
        // slow consumer does not hold up the other direction.
        final List<Exchange> ready = new ArrayList<Exchange>();
        synchronized (recvLock) {
            ReorderBuffer buffer = recvBuffers.get(flow);
            if (buffer == null) {
                buffer = new ReorderBuffer();
                recvBuffers.put(flow, buffer);
            }
            buffer.offer(seq.getValue(), exchange);
            buffer.drainTo(ready);
        }
        for (final Exchange e : ready) {
            next.deliver(e);
        }
    }

    /**
     * A per-flow reorder buffer over the 16-bit sequence space. A flow's sender
     * counter starts at 0, so the receiver expects 0 first and releases a
     * contiguous run from there, wrapping modulo 2^16.
     */
    private static final class ReorderBuffer {

        private final Map<Integer, Exchange> pending = new HashMap<Integer, Exchange>();
        private int nextExpected = 0;

        void offer(final int seq, final Exchange exchange) {
            pending.put(Integer.valueOf(seq), exchange);
        }

        void drainTo(final List<Exchange> out) {
            Exchange e;
            while ((e = pending.remove(Integer.valueOf(nextExpected))) != null) {
                out.add(e);
                nextExpected = (nextExpected + 1) & 0xFFFF;
            }
        }
    }
}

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
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.ConcurrencyClass;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;
import org.ccsds.moims.mo.mal.transport.chain.Outbound;
import org.ccsds.moims.mo.mal.transport.chain.Stage;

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
 * A gap that never fills leaves its successors buffered. With a gap timeout
 * (see {@link #OrderingStage(long)}), a flow whose next expected message has
 * not arrived within the timeout resumes from the lowest message held, so the
 * flow recovers when the sender or the receiver restarted (its sequence starts
 * again at 0, or the receiver joins mid-sequence) or a message was lost; the
 * timer releases the held messages even if nothing else arrives. Without a
 * timeout the stage waits for every message (ordered delivery over a lossy link
 * then needs a reliability stage below to fill the gap).
 * <p>
 * Messages are released under the receive lock, by the receiving thread or the
 * timer, so their release order is the order they are handed on in.
 */
public final class OrderingStage implements Stage {

    private static final Logger LOGGER = Logger.getLogger(OrderingStage.class.getName());

    private final Object sendLock = new Object();
    private final Object recvLock = new Object();
    private final Map<Flow, Long> sendCounters = new HashMap<Flow, Long>();
    private final Map<Flow, ReorderBuffer> recvBuffers = new HashMap<Flow, ReorderBuffer>();
    private final long gapTimeoutNanos;

    /**
     * The timer that releases held messages after the gap timeout: one daemon
     * thread shared by every ordering stage.
     */
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        final Thread thread = new Thread(r, "mal-ordering-gap-timer");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * An ordering stage that waits for every message of a flow, however long.
     */
    public OrderingStage() {
        this(0);
    }

    /**
     * @param gapTimeoutMillis How long a flow waits for its next expected
     * message before resuming from the lowest message held; zero or negative
     * waits indefinitely.
     */
    public OrderingStage(final long gapTimeoutMillis) {
        this.gapTimeoutNanos = (gapTimeoutMillis > 0) ? TimeUnit.MILLISECONDS.toNanos(gapTimeoutMillis) : 0;
    }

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
    public void outbound(final Exchange exchange, final Outbound next) throws MALException {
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
    public void inbound(final Exchange exchange, final Inbound next) throws MALException {
        final UShort seq = OrderSeq.read(exchange.supplements());
        if (seq == null) {
            // Not an ordered message; pass straight through.
            next.deliver(exchange);
            return;
        }
        // The sequence is the chain's own: the application does not see it.
        OrderSeq.remove(exchange.supplements());
        final Flow flow = Flow.of(exchange.header());
        synchronized (recvLock) {
            ReorderBuffer buffer = recvBuffers.get(flow);
            if (buffer == null) {
                buffer = new ReorderBuffer();
                recvBuffers.put(flow, buffer);
            }
            buffer.next = next;
            buffer.offer(seq.getValue(), exchange);
            release(flow, buffer, System.nanoTime());
        }
    }

    /**
     * Hands on the contiguous run that is ready, and arms the gap timer if
     * messages remain held. Called with the receive lock held.
     */
    private void release(final Flow flow, final ReorderBuffer buffer, final long now)
            throws MALException {
        final List<Exchange> ready = new ArrayList<Exchange>();
        buffer.drainTo(ready);
        if (buffer.pending.isEmpty()) {
            buffer.gapSince = -1;
        } else if (!ready.isEmpty() || buffer.gapSince < 0) {
            buffer.gapSince = now;
        }
        for (final Exchange e : ready) {
            buffer.next.deliver(e);
        }
        if (gapTimeoutNanos > 0 && buffer.gapSince >= 0 && !buffer.timerArmed) {
            buffer.timerArmed = true;
            TIMER.schedule(() -> onGapTimer(flow, buffer),
                    buffer.gapSince + gapTimeoutNanos - now, TimeUnit.NANOSECONDS);
        }
    }

    private void onGapTimer(final Flow flow, final ReorderBuffer buffer) {
        synchronized (recvLock) {
            buffer.timerArmed = false;
            if (recvBuffers.get(flow) != buffer || buffer.gapSince < 0) {
                return;
            }
            final long now = System.nanoTime();
            try {
                if (now - buffer.gapSince >= gapTimeoutNanos) {
                    // The gap did not fill in time: resume from the lowest held.
                    buffer.skipToLowestHeld();
                    buffer.gapSince = now;
                }
                release(flow, buffer, now);
            } catch (MALException | RuntimeException ex) {
                LOGGER.log(Level.WARNING, "Could not release held messages of a flow", ex);
            }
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
        /**
         * When the current gap began (System.nanoTime), or -1 if none.
         */
        private long gapSince = -1;
        private boolean timerArmed;
        private Inbound next;

        /**
         * Moves the expected sequence to the held message nearest after it,
         * modulo 2^16.
         */
        void skipToLowestHeld() {
            int best = -1;
            int bestDistance = Integer.MAX_VALUE;
            for (final Integer seq : pending.keySet()) {
                final int distance = (seq.intValue() - nextExpected) & 0xFFFF;
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = seq.intValue();
                }
            }
            if (best >= 0) {
                nextExpected = best;
            }
        }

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

/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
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
package esa.mo.mal.impl.transport;

import esa.mo.mal.impl.transport.chain.ChainSettings;
import esa.mo.mal.impl.transport.chain.Flow;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.DeliveryFailedException;
import org.ccsds.moims.mo.mal.InternalException;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.Attribute;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.NamedValue;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.ULong;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;
import org.ccsds.moims.mo.mal.transport.chain.Priority;

/**
 * Guaranteed delivery for a {@link ChainTransport}: every sent message is
 * retransmitted until the receiving transport acknowledges it, and the
 * receiving transport delivers each message once. Enabled by the chain setting
 * {@value ChainSettings#RELIABILITY}; both ends need it.
 *
 * <p>
 * <b>Wire format.</b> The extension adds supplements to the MAL header and
 * no framing of its own, so every binding carries it unchanged.
 * <ul>
 * <li>A data message carries {@code orderSeq} (UShort: its sequence in its
 * flow, modulo 65536, starting at 0) and {@code flowId} (ULong: a random
 * identifier of the sending flow, chosen anew each time the sender starts
 * the flow, so that a receiver tells a restarted sender from a duplicate). A
 * flow is the messages of one sender to one receiver for one operation
 * ({@link Flow}).</li>
 * <li>An acknowledgement is a MAL message without a body, of interaction
 * SEND, from the receiver of the flow to its sender, for the flow's service
 * area, service, operation and area version, at CONTROL priority. It carries
 * {@code flowId}, {@code ackSeq} (UShort: the highest sequence received with
 * all its predecessors) and {@code ackMask} (ULong: bit <i>i</i> set when
 * sequence {@code ackSeq + 1 + i} has also been received). A message that
 * carries {@code ackSeq} is consumed by the receiving transport and never
 * delivered; acknowledgements are not themselves acknowledged.</li>
 * </ul>
 *
 * <p>
 * <b>Sender.</b> A message takes the next sequence of its flow, is sent, and
 * is kept until acknowledged. A message is sent only within
 * {@value ChainSettings#WINDOW} sequences of the oldest unacknowledged message
 * of its flow, otherwise its send waits; the window is at most 64, so that
 * every unacknowledged message is within the reach of an acknowledgement's
 * mask. A message not acknowledged
 * within the retransmission timeout is sent again, with the same sequence and
 * encoded anew, the timeout growing by the backoff factor after each attempt.
 * After the configured number of attempts the sender gives up: the message is
 * reported to its endpoint's listener as a DELIVERY_FAILED transmit error. The
 * timer of an attempt starts once the message is written, so a message queued
 * behind a slow link is not sent again before it has left. A send whose first
 * transmission fails throws, as without reliability, and its sequence is
 * reused.
 *
 * <p>
 * <b>Receiver.</b> Each received data message is acknowledged, at once or,
 * with an acknowledgement delay, once per delay for all messages received in
 * it; a duplicate is acknowledged again and dropped. With ordering on, a flow's
 * messages are delivered in sequence order, a message received early being
 * held until its predecessors arrive; otherwise they are delivered as they
 * arrive. A gap that lasts longer than the reorder timeout (by default the time
 * the sender takes to give up) is skipped. A receiver that sees a flow for the
 * first time starts it at 0, or at the received sequence if that is not one of
 * the first {@value ChainSettings#WINDOW} (it joined a flow already running,
 * for example after a restart).
 *
 * <p>
 * <b>Bounds.</b> A receiver tracks at most {@value ChainSettings#REORDER_FLOWS}
 * flows (a new flow beyond it replaces the least recently active one, whose
 * held messages are released in order) and holds at most
 * {@value ChainSettings#REORDER_HELD} messages received early, in all flows (a
 * message beyond it makes its flow skip its gap). A sender tracks at most as
 * many idle flows; a replaced flow restarts with a new flow identifier.
 */
final class Reliability {

    /**
     * The supplement that names the sending flow.
     */
    static final Identifier FLOW_ID = new Identifier("flowId");
    /**
     * The supplement of an acknowledgement that carries its cumulative
     * sequence; its presence marks a message as an acknowledgement.
     */
    static final Identifier ACK_SEQ = new Identifier("ackSeq");
    /**
     * The supplement of an acknowledgement that carries its selective bits.
     */
    static final Identifier ACK_MASK = new Identifier("ackMask");

    private static final Logger LOGGER = Logger.getLogger(Reliability.class.getName());
    /**
     * Half the sequence space: a sequence less than this far ahead of another
     * follows it, any other precedes it.
     */
    private static final int HALF = OrderSeq.MODULUS / 2;
    private static final int SEQUENCE_MASK = OrderSeq.MODULUS - 1;
    private static final int MASK_BITS = 64;
    private static final int WORKERS = 2;

    /**
     * What the reliability layer needs from its transport.
     */
    interface Network {

        /**
         * Sends a message to its destination, returning once it is written.
         *
         * @param message The message.
         * @throws MALTransmitErrorException If it cannot be sent.
         */
        void transmit(TransportMessage message) throws MALTransmitErrorException;

        /**
         * Creates the acknowledgement of a received message's flow.
         *
         * @param received The header of a received message of the flow.
         * @param supplements The acknowledgement's supplements.
         * @return The acknowledgement, or null if none can be created.
         * @throws MALException If the acknowledgement cannot be created.
         */
        TransportMessage acknowledgement(MALMessageHeader received, NamedValueList supplements)
                throws MALException;

        /**
         * Hands on a received message for dispatch to its endpoint.
         *
         * @param message The message.
         */
        void deliver(TransportMessage message);

        /**
         * Reports that the sender gave up on a message.
         *
         * @param message The message.
         * @param attempts The times it was sent.
         */
        void failed(TransportMessage message, int attempts);
    }

    private final Network network;
    private final long rtoMillis;
    private final int maxAttempts;
    private final double backoff;
    private final int window;
    private final long ackDelayMillis;
    private final boolean ordering;
    private final long gapTimeoutMillis;
    private final int maxFlows;
    private final int maxHeld;
    private final ScheduledExecutorService timer;
    private final ExecutorService workers;
    private volatile boolean closed;

    /**
     * The sending flows, least recently used first; guarded by itself, as is
     * {@link #sendFlowsById}.
     */
    private final Map<Flow, SendFlow> sendFlows = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<Long, SendFlow> sendFlowsById = new HashMap<>();

    /**
     * The receiving flows, least recently active first; guarded by
     * {@link #receiveLock}, as is all receiving state.
     */
    private final Map<Long, ReceiveFlow> receiveFlows = new LinkedHashMap<>(16, 0.75f, true);
    private final Object receiveLock = new Object();
    private int held;

    private final AtomicLong retransmissions = new AtomicLong();
    private final AtomicLong duplicates = new AtomicLong();
    private final AtomicLong acknowledgements = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();

    /**
     * @param settings The transport's chain settings, with reliability on.
     * @param network The transport.
     */
    Reliability(final ChainSettings settings, final Network network) {
        this.network = network;
        this.rtoMillis = settings.rtoMillis();
        this.maxAttempts = settings.maxAttempts();
        this.backoff = settings.backoff();
        this.window = settings.window();
        this.ackDelayMillis = settings.ackDelayMillis();
        this.ordering = settings.ordering();
        this.gapTimeoutMillis = settings.reorderTimeoutMillis();
        this.maxFlows = settings.reorderFlows();
        this.maxHeld = settings.reorderHeld();
        this.timer = Executors.newSingleThreadScheduledExecutor(r -> {
            final Thread thread = new Thread(r, "mal-reliability-timer");
            thread.setDaemon(true);
            return thread;
        });
        this.workers = Executors.newFixedThreadPool(WORKERS, r -> {
            final Thread thread = new Thread(r, "mal-reliability");
            thread.setDaemon(true);
            return thread;
        });
    }

    // ---------------------------------------------------------------- sender

    /**
     * Sends a message and keeps it until it is acknowledged. Waits while its
     * flow has a full window of unacknowledged messages.
     *
     * @param message The message.
     * @throws MALTransmitErrorException If its first transmission fails, or the
     * wait is interrupted or ended by closing.
     */
    void send(final TransportMessage message) throws MALTransmitErrorException {
        final MALMessageHeader header = message.getHeader();
        if (header.getSupplements() == null) {
            // Nothing to carry the sequence in: sent without guarantee.
            network.transmit(message);
            return;
        }
        final Flow key = Flow.of(header);
        while (true) {
            final SendFlow flow = sendFlow(key);
            synchronized (flow.sendLock) {
                final Pending pending;
                synchronized (flow) {
                    if (flow.replaced) {
                        continue; // replaced while idle: take the new state
                    }
                    try {
                        while (flow.windowFull(window) && !closed) {
                            flow.wait();
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new MALTransmitErrorException(header, new InternalException(
                                "Interrupted while waiting for acknowledgements"), null);
                    }
                    if (closed) {
                        throw new MALTransmitErrorException(header,
                                new DeliveryFailedException("The transport is closed"), null);
                    }
                    pending = new Pending(message, flow.next, rtoMillis);
                    flow.next++;
                    flow.unacked.put(pending.seq, pending);
                }
                try {
                    transmit(flow, pending);
                } catch (MALTransmitErrorException ex) {
                    synchronized (flow) {
                        // Not sent: the sequence is free again (no later one
                        // was taken, as the send lock is held).
                        flow.unacked.remove(pending.seq);
                        flow.next--;
                        flow.notifyAll();
                    }
                    throw ex;
                }
                arm(flow, pending);
                return;
            }
        }
    }

    /**
     * @return The state of a sending flow, created if new.
     */
    private SendFlow sendFlow(final Flow key) {
        synchronized (sendFlows) {
            SendFlow flow = sendFlows.get(key);
            if (flow == null) {
                long id;
                do {
                    id = ThreadLocalRandom.current().nextLong() & Long.MAX_VALUE;
                } while (sendFlowsById.containsKey(id));
                flow = new SendFlow(id);
                sendFlows.put(key, flow);
                sendFlowsById.put(id, flow);
                replaceIdleFlows();
            }
            return flow;
        }
    }

    /**
     * Stops tracking the least recently used idle flows beyond the limit.
     * Called with {@link #sendFlows} locked.
     */
    private void replaceIdleFlows() {
        final Iterator<SendFlow> it = sendFlows.values().iterator();
        int excess = sendFlows.size() - maxFlows;
        while (excess > 0 && it.hasNext()) {
            final SendFlow candidate = it.next();
            synchronized (candidate) {
                // A sender that took this flow before it was replaced sees
                // the mark and takes the new state.
                if (candidate.unacked.isEmpty()) {
                    candidate.replaced = true;
                    it.remove();
                    sendFlowsById.remove(candidate.id);
                    excess--;
                }
            }
        }
    }

    /**
     * Sends one attempt of a message, its sequence and flow written into its
     * supplements for the time of the transmission only.
     */
    private void transmit(final SendFlow flow, final Pending pending)
            throws MALTransmitErrorException {
        final NamedValueList supplements = pending.message.getHeader().getSupplements();
        synchronized (pending) {
            OrderSeq.write(supplements, new UShort(pending.seq));
            write(supplements, FLOW_ID, new ULong(BigInteger.valueOf(flow.id)));
            try {
                network.transmit(pending.message);
            } finally {
                OrderSeq.remove(supplements);
                remove(supplements, FLOW_ID);
            }
        }
    }

    /**
     * Starts the timer of a message's current attempt.
     */
    private void arm(final SendFlow flow, final Pending pending) {
        final long delay;
        synchronized (flow) {
            if (flow.unacked.get(pending.seq) != pending) {
                return; // already acknowledged
            }
            delay = pending.timeoutMillis;
        }
        try {
            timer.schedule(() -> onTimeout(flow, pending), delay, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ex) {
            // Closed.
        }
    }

    private void onTimeout(final SendFlow flow, final Pending pending) {
        final boolean giveUp;
        synchronized (flow) {
            if (closed || flow.unacked.get(pending.seq) != pending) {
                return;
            }
            giveUp = pending.attempts >= maxAttempts;
            if (giveUp) {
                flow.unacked.remove(pending.seq);
                flow.notifyAll();
            } else {
                pending.attempts++;
                pending.timeoutMillis = (long) Math.min(pending.timeoutMillis * backoff,
                        Long.MAX_VALUE / 2);
            }
        }
        if (giveUp) {
            failures.incrementAndGet();
            execute(() -> network.failed(pending.message, pending.attempts));
            return;
        }
        execute(() -> {
            retransmissions.incrementAndGet();
            try {
                transmit(flow, pending);
            } catch (MALTransmitErrorException ex) {
                LOGGER.log(Level.FINE, "Retransmission failed; the next attempt follows", ex);
            }
            arm(flow, pending);
        });
    }

    /**
     * Applies an acknowledgement to its sending flow.
     */
    private void onAcknowledgement(final NamedValueList supplements) {
        final Long id = longOf(read(supplements, FLOW_ID));
        final Attribute seqValue = read(supplements, ACK_SEQ);
        if (id == null || !(seqValue instanceof UShort)) {
            LOGGER.log(Level.FINE, "Malformed acknowledgement dropped: {0}", supplements);
            return;
        }
        final Long maskValue = longOf(read(supplements, ACK_MASK));
        final long mask = (maskValue != null) ? maskValue : 0L;
        final int ackSeq = ((UShort) seqValue).getValue();
        final SendFlow flow;
        synchronized (sendFlows) {
            flow = sendFlowsById.get(id);
        }
        if (flow == null) {
            return;
        }
        synchronized (flow) {
            boolean released = false;
            final Iterator<Integer> it = flow.unacked.keySet().iterator();
            while (it.hasNext()) {
                final int seq = it.next();
                final int ahead = (seq - ackSeq - 1) & SEQUENCE_MASK;
                if (((ackSeq - seq) & SEQUENCE_MASK) < HALF
                        || (ahead < MASK_BITS && ((mask >>> ahead) & 1L) != 0)) {
                    it.remove();
                    released = true;
                }
            }
            if (released) {
                flow.notifyAll();
            }
        }
    }

    // -------------------------------------------------------------- receiver

    /**
     * Takes a received message: consumes an acknowledgement; acknowledges a
     * data message and hands it on once (in order, with ordering on); passes
     * any other message straight on.
     *
     * @param message The received message.
     */
    void receive(final TransportMessage message) {
        final MALMessageHeader header = message.getHeader();
        final NamedValueList supplements = header.getSupplements();
        if (supplements == null) {
            network.deliver(message);
            return;
        }
        if (read(supplements, ACK_SEQ) != null) {
            onAcknowledgement(supplements);
            return;
        }
        final UShort seq = OrderSeq.read(supplements);
        final Long id = longOf(read(supplements, FLOW_ID));
        if (seq == null || id == null) {
            // Not sent reliably.
            network.deliver(message);
            return;
        }
        // The sequence and the flow are the transport's own: the application
        // does not see them.
        OrderSeq.remove(supplements);
        remove(supplements, FLOW_ID);
        final boolean acknowledge;
        final ReceiveFlow flow;
        synchronized (receiveLock) {
            flow = receiveFlow(id, seq.getValue());
            flow.header = header;
            flow.connection = message.getConnection();
            accept(flow, seq.getValue(), message);
            acknowledge = !flow.ackScheduled;
            flow.ackScheduled = true;
        }
        if (acknowledge) {
            if (ackDelayMillis > 0) {
                schedule(() -> execute(() -> acknowledge(flow)), ackDelayMillis);
            } else {
                execute(() -> acknowledge(flow));
            }
        }
    }

    /**
     * @return The state of a receiving flow, created if new. Called with the
     * receive lock held.
     */
    private ReceiveFlow receiveFlow(final long id, final int seq) {
        ReceiveFlow flow = receiveFlows.get(id);
        if (flow == null) {
            if (receiveFlows.size() >= maxFlows) {
                final Iterator<ReceiveFlow> eldest = receiveFlows.values().iterator();
                final ReceiveFlow replaced = eldest.next();
                eldest.remove();
                replaced.replaced = true;
                while (!replaced.received.isEmpty()) {
                    skipGap(replaced);
                }
            }
            // A flow starts at 0; a first sequence beyond the first window
            // means this receiver joined a flow already running.
            flow = new ReceiveFlow(id, (seq < window) ? 0 : seq);
            receiveFlows.put(id, flow);
        }
        return flow;
    }

    /**
     * Records a data message and hands on what is ready. Called with the
     * receive lock held, so that messages are handed on in the order decided.
     */
    private void accept(final ReceiveFlow flow, final int seq, final TransportMessage message) {
        final int ahead = (seq - flow.expected) & SEQUENCE_MASK;
        if (ahead >= HALF || flow.received.contains(seq)) {
            duplicates.incrementAndGet();
            return;
        }
        if (ahead == 0) {
            network.deliver(message);
            flow.expected = (flow.expected + 1) & SEQUENCE_MASK;
            advance(flow);
            return;
        }
        flow.received.add(seq);
        if (ordering) {
            flow.early.put(seq, message);
            held++;
        } else {
            network.deliver(message);
        }
        if (flow.gapSince < 0) {
            flow.gapSince = System.nanoTime();
            armGap(flow);
        }
        // Too many messages held: this flow skips its gap.
        while ((held > maxHeld || flow.received.size() > maxHeld) && !flow.received.isEmpty()) {
            reportLimit(flow);
            skipGap(flow);
        }
    }

    /**
     * Moves the expected sequence past the messages already received after
     * it, handing on those held. Called with the receive lock held.
     */
    private void advance(final ReceiveFlow flow) {
        boolean moved = false;
        while (flow.received.remove(flow.expected)) {
            final TransportMessage early = flow.early.remove(flow.expected);
            if (early != null) {
                held--;
                network.deliver(early);
            }
            flow.expected = (flow.expected + 1) & SEQUENCE_MASK;
            moved = true;
        }
        if (flow.received.isEmpty()) {
            flow.gapSince = -1;
        } else if (moved || flow.gapSince < 0) {
            flow.gapSince = System.nanoTime();
            armGap(flow);
        }
    }

    /**
     * Gives up on the missing sequences of a flow up to the first one
     * received. Called with the receive lock held.
     */
    private void skipGap(final ReceiveFlow flow) {
        int nearest = -1;
        int nearestDistance = Integer.MAX_VALUE;
        for (final Integer seq : flow.received) {
            final int distance = (seq - flow.expected) & SEQUENCE_MASK;
            if (distance < nearestDistance) {
                nearestDistance = distance;
                nearest = seq;
            }
        }
        if (nearest >= 0) {
            flow.expected = nearest;
            advance(flow);
        }
    }

    private void armGap(final ReceiveFlow flow) {
        if (flow.gapTimerArmed) {
            return;
        }
        flow.gapTimerArmed = true;
        final long due = flow.gapSince + TimeUnit.MILLISECONDS.toNanos(gapTimeoutMillis);
        schedule(() -> onGapTimer(flow), Math.max(0,
                TimeUnit.NANOSECONDS.toMillis(due - System.nanoTime()) + 1));
    }

    private void onGapTimer(final ReceiveFlow flow) {
        synchronized (receiveLock) {
            flow.gapTimerArmed = false;
            if (flow.replaced || flow.gapSince < 0) {
                return;
            }
            if (System.nanoTime() - flow.gapSince >= TimeUnit.MILLISECONDS.toNanos(gapTimeoutMillis)) {
                LOGGER.log(Level.FINE, "Flow {0}: sequence {1} did not arrive in time; skipped",
                        new Object[]{flow.id, flow.expected});
                skipGap(flow);
            }
            if (flow.gapSince >= 0) {
                armGap(flow);
            }
        }
    }

    /**
     * Sends the acknowledgement of a flow, built from its state when sent, so
     * that one acknowledgement covers every message received until then.
     */
    private void acknowledge(final ReceiveFlow flow) {
        final MALMessageHeader received;
        final ChainChannel connection;
        final NamedValueList supplements = new NamedValueList();
        synchronized (receiveLock) {
            flow.ackScheduled = false;
            received = flow.header;
            connection = flow.connection;
            long mask = 0;
            for (final Integer seq : flow.received) {
                final int bit = (seq - flow.expected) & SEQUENCE_MASK;
                if (bit < MASK_BITS) {
                    mask |= 1L << bit;
                }
            }
            write(supplements, FLOW_ID, new ULong(BigInteger.valueOf(flow.id)));
            write(supplements, ACK_SEQ, new UShort((flow.expected - 1) & SEQUENCE_MASK));
            write(supplements, ACK_MASK, new ULong(new BigInteger(Long.toUnsignedString(mask))));
        }
        Priority.write(supplements, Priority.CONTROL);
        try {
            final TransportMessage ack = network.acknowledgement(received, supplements);
            if (ack != null) {
                ack.setConnection(connection);
                network.transmit(ack);
                acknowledgements.incrementAndGet();
            }
        } catch (MALException | MALTransmitErrorException | RuntimeException ex) {
            LOGGER.log(Level.FINE, "Acknowledgement not sent; the sender will retransmit", ex);
        }
    }

    private void reportLimit(final ReceiveFlow flow) {
        LOGGER.log(Level.FINE, "Flow {0}: the messages held reached {1}; its gap is skipped",
                new Object[]{flow.id, maxHeld});
    }

    // ---------------------------------------------------------------- common

    /**
     * Stops: waiting senders fail, and unacknowledged messages are no longer
     * retransmitted.
     */
    void close() {
        closed = true;
        final List<SendFlow> flows;
        synchronized (sendFlows) {
            flows = new ArrayList<>(sendFlows.values());
        }
        for (final SendFlow flow : flows) {
            synchronized (flow) {
                flow.notifyAll();
            }
        }
        timer.shutdownNow();
        workers.shutdownNow();
    }

    /**
     * @return The retransmissions made (for diagnostics and tests).
     */
    long retransmissions() {
        return retransmissions.get();
    }

    /**
     * @return The duplicates received and dropped.
     */
    long duplicates() {
        return duplicates.get();
    }

    /**
     * @return The acknowledgements sent.
     */
    long acknowledgements() {
        return acknowledgements.get();
    }

    /**
     * @return The messages the sender gave up on.
     */
    long failures() {
        return failures.get();
    }

    /**
     * @return The messages sent and not yet acknowledged, in all flows.
     */
    int unacknowledged() {
        final List<SendFlow> flows;
        synchronized (sendFlows) {
            flows = new ArrayList<>(sendFlows.values());
        }
        int count = 0;
        for (final SendFlow flow : flows) {
            synchronized (flow) {
                count += flow.unacked.size();
            }
        }
        return count;
    }

    private void execute(final Runnable task) {
        try {
            workers.execute(task);
        } catch (RejectedExecutionException ex) {
            // Closed.
        }
    }

    private void schedule(final Runnable task, final long delayMillis) {
        try {
            timer.schedule(task, delayMillis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ex) {
            // Closed.
        }
    }

    private static Attribute read(final NamedValueList supplements, final Identifier key) {
        for (final NamedValue entry : supplements) {
            if (entry != null && key.equals(entry.getName())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static void write(final NamedValueList supplements, final Identifier key,
            final Attribute value) {
        remove(supplements, key);
        supplements.add(new NamedValue(key, value));
    }

    private static void remove(final NamedValueList supplements, final Identifier key) {
        for (int i = supplements.size() - 1; i >= 0; i--) {
            final NamedValue entry = supplements.get(i);
            if (entry != null && key.equals(entry.getName())) {
                supplements.remove(i);
            }
        }
    }

    private static Long longOf(final Attribute value) {
        return (value instanceof ULong) ? ((ULong) value).getValue().longValue() : null;
    }

    /**
     * A sending flow.
     */
    private static final class SendFlow {

        private final long id;
        /**
         * Held while a first transmission is made, so that a flow's sequences
         * are taken and sent in order.
         */
        private final Object sendLock = new Object();
        /**
         * The next sequence, before wrapping; guarded by this flow.
         */
        private long next;
        /**
         * The unacknowledged messages by sequence; guarded by this flow.
         */
        private final Map<Integer, Pending> unacked = new HashMap<>();
        /**
         * True once the flow is no longer tracked; guarded by this flow.
         */
        private boolean replaced;

        SendFlow(final long id) {
            this.id = id;
        }

        /**
         * @return True if the next message would be {@code window} or more
         * sequences past the oldest unacknowledged one. Called with this flow
         * locked.
         */
        boolean windowFull(final int window) {
            long oldest = Long.MAX_VALUE;
            for (final Pending pending : unacked.values()) {
                oldest = Math.min(oldest, pending.counter);
            }
            return oldest != Long.MAX_VALUE && next - oldest >= window;
        }
    }

    /**
     * A sent message awaiting its acknowledgement.
     */
    private static final class Pending {

        private final TransportMessage message;
        /**
         * The sequence before wrapping.
         */
        private final long counter;
        private final int seq;
        private int attempts = 1;
        private long timeoutMillis;

        Pending(final TransportMessage message, final long counter, final long timeoutMillis) {
            this.message = message;
            this.counter = counter;
            this.seq = (int) (counter & SEQUENCE_MASK);
            this.timeoutMillis = timeoutMillis;
        }
    }

    /**
     * A receiving flow; guarded by the receive lock.
     */
    private static final class ReceiveFlow {

        private final long id;
        private int expected;
        /**
         * The sequences received after a gap.
         */
        private final Set<Integer> received = new HashSet<>();
        /**
         * With ordering on, the messages received after a gap, held.
         */
        private final Map<Integer, TransportMessage> early = new HashMap<>();
        /**
         * The header of the latest message, which addresses the
         * acknowledgement.
         */
        private MALMessageHeader header;
        /**
         * The connection that the latest message arrived on; may be null.
         */
        private ChainChannel connection;
        private long gapSince = -1;
        private boolean gapTimerArmed;
        private boolean ackScheduled;
        private boolean replaced;

        ReceiveFlow(final long id, final int expected) {
            this.id = id;
            this.expected = expected;
        }
    }
}

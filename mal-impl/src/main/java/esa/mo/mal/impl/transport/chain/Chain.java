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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.Attr;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.ConcurrencyClass;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.Outbound;
import org.ccsds.moims.mo.mal.transport.chain.Stage;

/**
 * An assembled processing chain: an ordered list of {@link Stage}s above a
 * {@link Link}, built by {@link ChainBuilder}. A sent message flows
 * <em>down</em> from stage 0 (the top, MAL-facing) to the last stage and out
 * through the {@link PriorityEgress}; a received frame flows <em>up</em> the
 * stages to the MAL.
 *
 * <p>
 * <b>Threads.</b> Stage work runs on the calling thread, or on a shared worker
 * pool when one is configured. Each channel also owns two dedicated threads: the
 * egress writer (the only caller of {@code link.send}) and the delivery thread
 * (the only caller of the MAL delivery target), so neither a slow link nor slow
 * consumer code ever runs on a shared worker or under a framework lock.
 *
 * <p>
 * <b>The chain introduces no reordering of its own.</b> Parallel workers finish
 * out of order, so the chain sequences messages between serialisation points:
 * <ul>
 * <li>A message takes a sequence number on entry ({@code send} / {@code
 * inbound}).</li>
 * <li>Each {@code CHANNEL_SERIAL} stage is fronted by a {@link SequenceGate}
 * that feeds it one message at a time in sequence order, and <em>re-sequences
 * whatever it emits</em> — so a stage that holds, reorders or reassembles (e.g.
 * the {@link OrderingStage}) defines the order downstream.</li>
 * <li>The two terminals are gates too: egress submits to the priority queue in
 * sequence order, and delivery hands to the MAL in sequence order.</li>
 * <li>A message dropped or failed by a non-serial stage is explicitly
 * <em>skipped</em> at the next gate (and returns its egress slot), so a gap
 * never stalls the chain or leaks capacity.</li>
 * </ul>
 * Within one priority the wire therefore keeps send order; across priorities the
 * egress lets the higher priority overtake. Order across a link that does not
 * preserve it is restored end to end by the {@link OrderingStage}.
 *
 * <p>
 * <b>Back-pressure.</b> {@link #send} reserves an egress slot (fairly) on the
 * caller's thread <em>before</em> taking its sequence number, so a flooding
 * sender blocks without holding a sequence position that others would have to
 * wait behind.
 */
public final class Chain {

    private static final Logger LOGGER = Logger.getLogger(Chain.class.getName());
    private static final Attr<Long> SEQUENCE = Attr.of("chain.sequence");
    private static final Attr<Integer> EGRESS_SLOT = Attr.of("chain.egressSlot");
    private static final Attr<CompletableFuture<Void>> WRITTEN = Attr.of("chain.written");
    private static final SequenceGate.GatedAction SKIP = new SequenceGate.GatedAction() {
        @Override
        public void run() {
        }
    };

    private final Link link;
    private final CapabilitySet linkCapabilities;
    private final Inbound malDelivery;
    private final Executor pool;
    private final PriorityEgress egress;
    private final ExecutorService deliveryThread;
    private volatile Thread deliveryWorker;
    private final boolean directDelivery;
    private final AtomicLong downEntry = new AtomicLong(0);
    private final AtomicLong upEntry = new AtomicLong(0);
    private final int stageCount;

    // down[k]: the handle entering stage k (0 = top); down[n]: the egress terminal.
    private final Outbound[] down;
    // firstDownGate[k]: the first gate reached by a message entering the down path at k.
    private final SequenceGate[] firstDownGate;
    // up[k]: the handle entering stage k on the way up (n-1 = bottom).
    private final Inbound[] up;
    private final Inbound upTerminal;
    // firstUpGate[k + 1]: the first gate reached entering the up path at k; [0] = delivery.
    private final SequenceGate[] firstUpGate;

    Chain(final List<Stage> stages, final Link link, final CapabilitySet linkCapabilities,
            final Inbound malDelivery, final Executor pool, final int egressFramesPerClass,
            final long egressBytesPerClass, final boolean directDelivery) {
        this.link = link;
        this.linkCapabilities = linkCapabilities;
        this.malDelivery = malDelivery;
        this.pool = pool;
        this.directDelivery = directDelivery;
        this.egress = new PriorityEgress(link, egressFramesPerClass, egressBytesPerClass);
        this.deliveryThread = Executors.newSingleThreadExecutor(r -> {
            final Thread t = new Thread(r, "mal-delivery-" + link.remote());
            t.setDaemon(true);
            deliveryWorker = t;
            return t;
        });

        final List<Stage> ordered = new ArrayList<Stage>(stages);
        final int n = ordered.size();
        this.stageCount = n;

        // ---- down path, built bottom-up ----
        // The terminals restore per-channel order only where it can be lost:
        // with a worker pool, one sender's messages may finish out of order.
        // Without one, each thread runs its own messages through in order, and
        // the order between threads is arbitrary anyway, so no gate is needed.
        this.down = new Outbound[n + 1];
        this.firstDownGate = new SequenceGate[n + 1];
        if (pool != null) {
            final SequenceGate egressGate = new SequenceGate();
            this.down[n] = x -> egressGate.release(sequenceOf(x), () -> submitToEgress(x));
            this.firstDownGate[n] = egressGate;
        } else {
            this.down[n] = this::submitToEgress;
            this.firstDownGate[n] = null;
        }
        for (int i = n - 1; i >= 0; i--) {
            final Stage stage = ordered.get(i);
            final int next = i + 1;
            if (isSerial(stage)) {
                final SequenceGate gate = new SequenceGate();
                final AtomicLong out = new AtomicLong(0);
                this.down[i] = x -> gate.release(sequenceOf(x),
                        () -> runSerialDown(stage, x, next, out));
                this.firstDownGate[i] = gate;
            } else {
                this.down[i] = x -> runInlineDown(stage, x, next);
                this.firstDownGate[i] = this.firstDownGate[next];
            }
        }

        // ---- up path, built top-down ----
        this.up = new Inbound[n];
        this.firstUpGate = new SequenceGate[n + 1];
        if (pool != null) {
            final SequenceGate deliveryGate = new SequenceGate();
            this.upTerminal = x -> deliveryGate.release(sequenceOf(x), () -> handToDelivery(x));
            this.firstUpGate[0] = deliveryGate;
        } else {
            this.upTerminal = this::handToDelivery;
            this.firstUpGate[0] = null;
        }
        for (int i = 0; i < n; i++) {
            final Stage stage = ordered.get(i);
            final int next = i - 1;
            if (isSerial(stage)) {
                final SequenceGate gate = new SequenceGate();
                final AtomicLong out = new AtomicLong(0);
                this.up[i] = x -> gate.release(sequenceOf(x),
                        () -> runSerialUp(stage, x, next, out));
                this.firstUpGate[i + 1] = gate;
            } else {
                this.up[i] = x -> runInlineUp(stage, x, next);
                this.firstUpGate[i + 1] = this.firstUpGate[i];
            }
        }
    }

    /**
     * Mints an outbound exchange stamped with this chain's link capabilities.
     *
     * @param header The MAL message header. May be null for framework-internal
     * or test traffic.
     * @param body The decoded body to send.
     * @return A new exchange ready to be passed to {@link #send(Exchange)}.
     */
    public Exchange outbound(final MALMessageHeader header, final Object body) {
        return new ExchangeImpl(link, header, linkCapabilities, null, null, body, null);
    }

    /**
     * Sends an exchange down the chain. Blocks while the channel's egress is full
     * (back-pressure), then takes the message's sequence position.
     *
     * @param exchange The exchange to send. Must not be null.
     * @return Completed once the frame has been written to the link, or
     * exceptionally — with the cause — if a stage dropped or failed on it, the
     * write failed, or the chain closed first. Never left pending once the chain
     * is closed.
     * @throws MALException If interrupted while blocked, if the chain is closed,
     * or, when no worker pool is configured, if a stage fails before the first
     * serialisation point.
     */
    public CompletableFuture<Void> send(final Exchange exchange) throws MALException {
        return send(exchange, -1);
    }

    /**
     * As {@link #send(Exchange)}, waiting at most {@code admissionTimeoutMillis}
     * for egress capacity: a channel that stays full fails the send instead of
     * blocking the caller indefinitely. A message refused this way was never
     * admitted, so it is not sent later.
     *
     * @param exchange The exchange to send. Must not be null.
     * @param admissionTimeoutMillis The longest to wait for capacity; negative to
     * wait indefinitely.
     * @return The write outcome; see {@link #send(Exchange)}.
     * @throws MALException If no capacity freed up in time, or as for
     * {@link #send(Exchange)}.
     */
    public CompletableFuture<Void> send(final Exchange exchange, final long admissionTimeoutMillis)
            throws MALException {
        // Admission to the message's priority class: a full class blocks only
        // its own senders.
        final int reservedClass = egress.reserve(exchange.priority(), admissionTimeoutMillis);
        final CompletableFuture<Void> written = new CompletableFuture<Void>();
        setSlot(exchange, reservedClass);
        setWritten(exchange, written);
        setSequence(exchange, downEntry.getAndIncrement());
        if (pool == null) {
            try {
                down[0].forward(exchange);
            } catch (MALException | RuntimeException ex) {
                written.completeExceptionally(ex);
                throw ex;
            }
        } else {
            dispatchDown(0, exchange);
        }
        return written;
    }

    /**
     * Entry point for a frame received on this chain's own link.
     *
     * @param frame The received bytes. Must not be null.
     * @throws MALException See {@link #inbound(Link, ByteBuffer)}.
     */
    public void inbound(final ByteBuffer frame) throws MALException {
        inbound(link, frame);
    }

    /**
     * Entry point for a frame received on a link: mints an inbound exchange
     * that records the link it arrived on, takes its sequence position in
     * arrival order, and runs it up the chain.
     *
     * @param source The link the frame arrived on.
     * @param frame The received bytes. Must not be null.
     * @throws MALException If, when no worker pool is configured, a stage fails
     * before the first serialisation point.
     */
    public void inbound(final Link source, final ByteBuffer frame) throws MALException {
        runUp(new ExchangeImpl(source, null, linkCapabilities, null, null, null, frame));
    }

    /**
     * Entry point for a message that its link has already decoded (for example
     * HTTP, whose server maps HTTP headers to the MAL header): mints an inbound
     * exchange with the message's header and body and runs it up the chain as
     * {@link #inbound(Link, ByteBuffer)} does a frame. A decoding stage passes
     * it through, as it has a body.
     *
     * @param source The link the message arrived on.
     * @param header The message header. Must not be null.
     * @param body The decoded message. Must not be null.
     * @throws MALException If, when no worker pool is configured, a stage fails
     * before the first serialisation point.
     */
    public void inbound(final Link source, final MALMessageHeader header, final Object body)
            throws MALException {
        if (header == null || body == null) {
            throw new IllegalArgumentException("A decoded message needs a header and a body");
        }
        runUp(new ExchangeImpl(source, header, linkCapabilities, null, null, body, null));
    }

    private void runUp(final Exchange exchange) throws MALException {
        setSequence(exchange, upEntry.getAndIncrement());
        final int entry = stageCount - 1;
        if (pool == null) {
            upHandle(entry).deliver(exchange);
        } else {
            dispatchUp(entry, exchange);
        }
    }

    /**
     * Closes the chain: drains and stops the egress writer, lets queued
     * deliveries finish, and closes the link. Senders blocked on a full egress
     * fail.
     */
    public void close() {
        egress.close();
        deliveryThread.shutdown();
        if (Thread.currentThread() != deliveryWorker) {
            // Closed from a delivery callback, the delivery thread finishes the
            // queued deliveries and exits by itself; it must not wait for itself.
            try {
                deliveryThread.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        link.close();
    }

    // ------------------------------------------------------------------ down

    private void runSerialDown(final Stage stage, final Exchange x, final int next,
            final AtomicLong out) {
        final Emission emission = new Emission("down");
        Throwable failure = null;
        try {
            stage.outbound(x, e -> {
                emission.claimSingle();
                moveSlot(x, e);
                setSequence(e, out.getAndIncrement());
                dispatchDown(next, e);
            });
        } catch (MALException | RuntimeException ex) {
            failure = ex;
            LOGGER.log(Level.WARNING, "Stage " + stage.getClass().getName()
                    + " failed on an outbound message", ex);
        } finally {
            if (emission.close() == 0) {
                // Dropped: nothing was sequenced downstream, only the slot is returned.
                abandon(x, failure, stage);
            }
        }
    }

    private void runInlineDown(final Stage stage, final Exchange x, final int next)
            throws MALException {
        final Emission emission = new Emission("down");
        Throwable failure = null;
        try {
            stage.outbound(x, e -> {
                emission.claimSingle();
                if (e != x) {
                    moveSlot(x, e);
                    setSequence(e, sequenceOf(x));
                }
                down[next].forward(e);
            });
        } catch (MALException | RuntimeException ex) {
            failure = ex;
            throw ex;
        } finally {
            if (emission.close() == 0) {
                // Dropped or failed before forwarding: fill the gap downstream.
                skip(firstDownGate[next], x);
                abandon(x, failure, stage);
            }
        }
    }

    private void dispatchDown(final int entry, final Exchange x) {
        if (pool == null) {
            try {
                down[entry].forward(x);
            } catch (MALException | RuntimeException ex) {
                LOGGER.log(Level.WARNING, "Transport chain failed on an outbound message", ex);
            }
            return;
        }
        try {
            pool.execute(() -> {
                try {
                    down[entry].forward(x);
                } catch (MALException | RuntimeException ex) {
                    LOGGER.log(Level.WARNING, "Transport chain failed on an outbound message", ex);
                }
            });
        } catch (RejectedExecutionException ex) {
            LOGGER.log(Level.WARNING, "Worker pool rejected an outbound message; dropping it", ex);
            skip(firstDownGate[entry], x);
            abandon(x, ex, null);
        }
    }

    private void submitToEgress(final Exchange x) {
        try {
            final CompletableFuture<Void> written = writtenOf(x);
            setWritten(x, null);
            final int reservedClass = slotOf(x);
            if (reservedClass >= 0) {
                setSlot(x, -1);
                egress.submit(reservedClass, x.priority(), x.bytes(), x, written);
            } else {
                LOGGER.warning("Outbound message reached egress without a reserved slot");
                egress.submitUnreserved(x.priority(), x.bytes(), x, written);
            }
        } catch (RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Failed to submit an outbound message to egress", ex);
            abandon(x, ex, null);
        }
    }

    /**
     * The message will not reach the egress: return its slot and complete its
     * write outcome exceptionally with the cause.
     */
    private void abandon(final Exchange x, final Throwable cause, final Stage stage) {
        final int reservedClass = slotOf(x);
        if (reservedClass >= 0) {
            setSlot(x, -1);
            egress.cancelReservation(reservedClass);
        }
        final CompletableFuture<Void> written = writtenOf(x);
        if (written != null) {
            setWritten(x, null);
            written.completeExceptionally((cause != null) ? cause : new MALException(
                    "Outbound message dropped by stage "
                    + ((stage != null) ? stage.getClass().getName() : "(unknown)")));
        }
    }

    private static void moveSlot(final Exchange from, final Exchange to) {
        if (from == to) {
            return;
        }
        final int reservedClass = slotOf(from);
        if (reservedClass >= 0) {
            setSlot(from, -1);
            setSlot(to, reservedClass);
        }
        final CompletableFuture<Void> written = writtenOf(from);
        if (written != null) {
            setWritten(from, null);
            setWritten(to, written);
        }
    }

    // -------------------------------------------------------------------- up

    private Inbound upHandle(final int entry) {
        return (entry < 0) ? upTerminal : up[entry];
    }

    private void runSerialUp(final Stage stage, final Exchange x, final int next,
            final AtomicLong out) {
        try {
            // A serial stage may emit any number of frames, now or later; each is
            // re-sequenced in emission order.
            stage.inbound(x, e -> {
                setSequence(e, out.getAndIncrement());
                dispatchUp(next, e);
            });
        } catch (MALException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Stage " + stage.getClass().getName()
                    + " failed on an inbound message", ex);
        }
    }

    private void runInlineUp(final Stage stage, final Exchange x, final int next)
            throws MALException {
        final Emission emission = new Emission("up");
        try {
            stage.inbound(x, e -> {
                emission.claimSingle();
                if (e != x) {
                    setSequence(e, sequenceOf(x));
                }
                upHandle(next).deliver(e);
            });
        } finally {
            if (emission.close() == 0) {
                skip(firstUpGate[next + 1], x);
            }
        }
    }

    private void dispatchUp(final int entry, final Exchange x) {
        if (pool == null) {
            try {
                upHandle(entry).deliver(x);
            } catch (MALException | RuntimeException ex) {
                LOGGER.log(Level.WARNING, "Transport chain failed on an inbound message", ex);
            }
            return;
        }
        try {
            pool.execute(() -> {
                try {
                    upHandle(entry).deliver(x);
                } catch (MALException | RuntimeException ex) {
                    LOGGER.log(Level.WARNING, "Transport chain failed on an inbound message", ex);
                }
            });
        } catch (RejectedExecutionException ex) {
            LOGGER.log(Level.WARNING, "Worker pool rejected an inbound message; dropping it", ex);
            skip(firstUpGate[entry + 1], x);
        }
    }

    private void handToDelivery(final Exchange x) {
        if (directDelivery) {
            // The delivery target only hands off (it never blocks or runs
            // consumer code), so deliver on the calling thread, in order.
            try {
                malDelivery.deliver(x);
            } catch (MALException | RuntimeException ex) {
                LOGGER.log(Level.WARNING, "MAL delivery failed for an inbound message", ex);
            }
            return;
        }
        try {
            deliveryThread.execute(() -> {
                try {
                    malDelivery.deliver(x);
                } catch (MALException | RuntimeException ex) {
                    LOGGER.log(Level.WARNING, "MAL delivery failed for an inbound message", ex);
                }
            });
        } catch (RejectedExecutionException ex) {
            LOGGER.log(Level.WARNING, "Chain closed; dropping an inbound message", ex);
        }
    }

    // ---------------------------------------------------------------- common

    private static boolean isSerial(final Stage stage) {
        return stage.concurrency() == ConcurrencyClass.CHANNEL_SERIAL;
    }

    // The chain's own per-message bookkeeping lives in fields of its exchanges
    // (no per-message map); an exchange of another implementation, which a
    // stage may forward, carries it as attributes instead.

    private static long sequenceOf(final Exchange x) {
        if (x instanceof ExchangeImpl) {
            final long sequence = ((ExchangeImpl) x).chainSequence;
            if (sequence >= 0) {
                return sequence;
            }
        } else {
            final Long sequence = x.attr(SEQUENCE);
            if (sequence != null) {
                return sequence.longValue();
            }
        }
        throw new IllegalStateException("Exchange has no chain sequence; "
                + "send it through Chain.send or forward the exchange you were given");
    }

    private static void setSequence(final Exchange x, final long sequence) {
        if (x instanceof ExchangeImpl) {
            ((ExchangeImpl) x).chainSequence = sequence;
        } else {
            x.setAttr(SEQUENCE, Long.valueOf(sequence));
        }
    }

    /**
     * @return The egress class the message holds a slot in, or -1 for none.
     */
    private static int slotOf(final Exchange x) {
        if (x instanceof ExchangeImpl) {
            return ((ExchangeImpl) x).chainSlot;
        }
        final Integer slot = x.attr(EGRESS_SLOT);
        return (slot != null) ? slot : -1;
    }

    private static void setSlot(final Exchange x, final int reservedClass) {
        if (x instanceof ExchangeImpl) {
            ((ExchangeImpl) x).chainSlot = reservedClass;
        } else {
            x.setAttr(EGRESS_SLOT, (reservedClass >= 0) ? Integer.valueOf(reservedClass) : null);
        }
    }

    private static CompletableFuture<Void> writtenOf(final Exchange x) {
        return (x instanceof ExchangeImpl) ? ((ExchangeImpl) x).chainWritten : x.attr(WRITTEN);
    }

    private static void setWritten(final Exchange x, final CompletableFuture<Void> written) {
        if (x instanceof ExchangeImpl) {
            ((ExchangeImpl) x).chainWritten = written;
        } else {
            x.setAttr(WRITTEN, written);
        }
    }

    private static void skip(final SequenceGate gate, final Exchange x) {
        if (gate == null) {
            return; // no gate downstream: nothing waits for this sequence
        }
        try {
            gate.release(sequenceOf(x), SKIP);
        } catch (MALException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Failed to skip a dropped message at a gate", ex);
        }
    }

    /**
     * Counts the frames a stage forwards for one message, enforcing the emission
     * rules of {@link Stage}. Thread-safe, since a misbehaving stage may forward
     * from another thread.
     */
    private static final class Emission {

        private final String direction;
        private int count;
        private boolean closed;

        Emission(final String direction) {
            this.direction = direction;
        }

        synchronized void claimSingle() {
            if (closed) {
                throw new IllegalStateException("A stage may only forward during its own "
                        + direction + " call, unless it is CHANNEL_SERIAL on the way up");
            }
            if (count >= 1) {
                throw new IllegalStateException("A stage may forward at most one frame per "
                        + "message on the way " + direction
                        + " (only a CHANNEL_SERIAL stage on the way up may split or reassemble)");
            }
            count++;
        }

        synchronized int close() {
            closed = true;
            return count;
        }
    }
}

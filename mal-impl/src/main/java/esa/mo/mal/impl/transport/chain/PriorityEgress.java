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
import java.util.Comparator;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.Priority;

/**
 * The per-channel egress: <b>bounded queues per priority class</b>, drained in
 * priority order by a single dedicated writer thread. It replaces a
 * whole-channel FIFO, which starves latency-sensitive traffic on a slow link
 * (the OPS-SAT SPP-over-CAN case).
 *
 * <ul>
 * <li><b>Priority order.</b> Higher priority leaves first; within equal
 * priority, FIFO. So a {@code CONTROL} Heartbeat overtakes a flood of bulk
 * messages regardless of queue depth.</li>
 * <li><b>Back-pressure per class.</b> Priorities fall into four classes:
 * {@code LOW} (0–127), {@code NORMAL} (128–191), {@code HIGH} (192–254) and
 * {@code CONTROL} (255). Each class has its own bound, so a sender waits only
 * while <em>its own class</em> is full: bulk traffic filling the NORMAL class
 * never delays a CONTROL message's admission. A class is full when it holds its
 * frame limit (reserved, queued or being written) or when the bytes it has
 * queued reach its byte limit. Bytes are known only once a message is encoded,
 * after admission, so the byte limit is a high-water mark: a sender is admitted
 * while the class is below it, and a class can exceed it by the messages
 * admitted but not yet queued (at most its frame limit). A message larger than
 * the byte limit is still sent, alone in its class.</li>
 * <li><b>Back-pressure at admission.</b> A sender {@link #reserve reserves} a
 * slot in its class before its message enters the chain, so a flooding flow
 * blocks on its own thread, and slots are handed to waiting senders of the
 * class in arrival order. {@link #submit} never blocks, so nothing is ever held
 * up behind a full queue while owning a sequence position.</li>
 * <li><b>Dedicated writer.</b> The single writer is the only caller of
 * {@code link.send}, so a slow or blocking link never ties up the shared worker
 * pool, and writes to one link are naturally serialised. A slot and its bytes
 * are released once the frame has been written.</li>
 * </ul>
 *
 * Strict priority between classes means a saturating higher class can hold a
 * lower class back indefinitely; that is the intended behaviour on a
 * constrained link.
 */
public final class PriorityEgress {

    /**
     * The number of priority classes.
     */
    public static final int CLASSES = 4;

    /**
     * The default frame limit of each class.
     */
    public static final int DEFAULT_FRAMES_PER_CLASS = 32;

    /**
     * The default byte limit (high-water mark) of each class: 4 MiB.
     */
    public static final long DEFAULT_BYTES_PER_CLASS = 4L * 1024 * 1024;

    private static final Logger LOGGER = Logger.getLogger(PriorityEgress.class.getName());
    private static final long POLL_MILLIS = 100;
    private static final String[] CLASS_NAMES = {"LOW", "NORMAL", "HIGH", "CONTROL"};

    private final Link link;
    private final Semaphore[] slots = new Semaphore[CLASSES];
    private final long[] queuedBytes = new long[CLASSES];
    private final Object[] byteLocks = new Object[CLASSES];
    private final long bytesPerClass;
    private final PriorityBlockingQueue<Item> queue;
    private final AtomicLong sequence = new AtomicLong(0);
    private final Thread writer;
    private volatile boolean running = true;

    /**
     * An egress with the default byte limit per class.
     *
     * @param link The link to write to. Must not be null.
     * @param framesPerClass The frame limit of each class. Must be positive.
     */
    public PriorityEgress(final Link link, final int framesPerClass) {
        this(link, framesPerClass, DEFAULT_BYTES_PER_CLASS);
    }

    /**
     * @param link The link to write to. Must not be null.
     * @param framesPerClass The frame limit of each class: frames reserved,
     * queued or being written. Must be positive.
     * @param bytesPerClass The byte limit (high-water mark) of each class.
     * Must be positive.
     */
    public PriorityEgress(final Link link, final int framesPerClass, final long bytesPerClass) {
        if (link == null) {
            throw new IllegalArgumentException("link must not be null");
        }
        if (framesPerClass <= 0) {
            throw new IllegalArgumentException("frames per class must be positive");
        }
        if (bytesPerClass <= 0) {
            throw new IllegalArgumentException("bytes per class must be positive");
        }
        this.link = link;
        this.bytesPerClass = bytesPerClass;
        for (int c = 0; c < CLASSES; c++) {
            slots[c] = new Semaphore(framesPerClass, true);
            byteLocks[c] = new Object();
        }
        this.queue = new PriorityBlockingQueue<Item>(framesPerClass, ITEM_ORDER);
        this.writer = new Thread(new Runnable() {
            @Override
            public void run() {
                drainLoop();
            }
        }, "mal-egress-" + link.remote());
        this.writer.setDaemon(true);
        this.writer.start();
    }

    /**
     * @param priority A message priority; null means NORMAL.
     * @return Its class: 0 (LOW) to 3 (CONTROL).
     */
    public static int classOf(final UOctet priority) {
        final int value = (priority != null) ? priority.getValue() : Priority.NORMAL.getValue();
        if (value < 128) {
            return 0;
        }
        if (value < 192) {
            return 1;
        }
        if (value < 255) {
            return 2;
        }
        return 3;
    }

    /**
     * Reserves a slot in the priority's class, blocking (fairly, within the
     * class) while the class is full, for at most the given time.
     *
     * @param priority The message priority; null means NORMAL.
     * @param timeoutMillis The longest to wait; negative to wait indefinitely.
     * @return The reserved class, to pass to {@link #submit} or
     * {@link #cancelReservation}.
     * @throws MALException If the class stayed full for the whole time, if
     * interrupted while waiting, or if the egress is closed.
     */
    public int reserve(final UOctet priority, final long timeoutMillis) throws MALException {
        final int c = classOf(priority);
        final long deadline = (timeoutMillis < 0) ? Long.MAX_VALUE
                : System.currentTimeMillis() + timeoutMillis;
        acquireSlot(c, deadline, timeoutMillis);
        try {
            awaitBytes(c, deadline, timeoutMillis);
        } catch (MALException | RuntimeException ex) {
            slots[c].release();
            throw ex;
        }
        return c;
    }

    private void acquireSlot(final int c, final long deadline, final long timeoutMillis)
            throws MALException {
        // Fast path: while nobody waits in the class, take a free slot at once.
        // On a fair semaphore a timed acquire queues behind any waiter even
        // when permits are free, so under concurrent senders every send would
        // park and hand off; the untimed tryAcquire takes an available permit
        // directly. It is used only when no sender of the class is queued: once
        // the class is full and senders wait, they all go through the fair
        // queue, so a flooding sender returning for its next slot cannot
        // overtake one already waiting.
        final Semaphore classSlots = slots[c];
        if (running && !classSlots.hasQueuedThreads() && classSlots.tryAcquire()) {
            return;
        }
        try {
            while (!classSlots.tryAcquire(POLL_MILLIS, TimeUnit.MILLISECONDS)) {
                checkWaiting(c, deadline, timeoutMillis);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new MALException("Interrupted while waiting for egress capacity", ex);
        }
        if (!running) {
            classSlots.release();
            throw new MALException("Egress is closed");
        }
    }

    private void awaitBytes(final int c, final long deadline, final long timeoutMillis)
            throws MALException {
        final Object lock = byteLocks[c];
        synchronized (lock) {
            while (queuedBytes[c] >= bytesPerClass) {
                checkWaiting(c, deadline, timeoutMillis);
                try {
                    lock.wait(POLL_MILLIS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new MALException("Interrupted while waiting for egress capacity", ex);
                }
            }
        }
    }

    private void checkWaiting(final int c, final long deadline, final long timeoutMillis)
            throws MALException {
        if (!running) {
            throw new MALException("Egress is closed");
        }
        if (System.currentTimeMillis() >= deadline) {
            throw new MALException("Egress " + CLASS_NAMES[c] + " class to " + link.remote()
                    + " stayed full for " + timeoutMillis + " ms");
        }
    }

    /**
     * Returns a reserved slot that will not be used (the message was dropped or
     * failed before reaching the egress).
     *
     * @param reservedClass The class returned by {@link #reserve}.
     */
    public void cancelReservation(final int reservedClass) {
        slots[reservedClass].release();
    }

    /**
     * Queues a frame for which the caller holds a reservation, completing
     * {@code written} once the frame has been written to the link (or
     * exceptionally if the write failed or the egress closed first). Never
     * blocks. The frame is ordered by its priority; its slot and bytes count
     * against the reserved class, even if a stage changed the priority since.
     *
     * @param reservedClass The class returned by {@link #reserve}.
     * @param priority The message priority; null means NORMAL.
     * @param frame The frame to send. Must not be null.
     * @param written Completed with the outcome of the write; may be null.
     */
    public void submit(final int reservedClass, final UOctet priority, final ByteBuffer frame,
            final CompletableFuture<Void> written) {
        offer(priority, frame, null, reservedClass, written);
    }

    /**
     * As {@link #submit(int, UOctet, ByteBuffer, CompletableFuture)}, with the
     * exchange the frame encodes, which the link receives with the frame (see
     * {@link Link#send(ByteBuffer, Exchange)}).
     *
     * @param reservedClass The class returned by {@link #reserve}.
     * @param priority The message priority; null means NORMAL.
     * @param frame The frame to send. Must not be null.
     * @param exchange The exchange the frame encodes; may be null.
     * @param written Completed with the outcome of the write; may be null.
     */
    public void submit(final int reservedClass, final UOctet priority, final ByteBuffer frame,
            final Exchange exchange, final CompletableFuture<Void> written) {
        offer(priority, frame, exchange, reservedClass, written);
    }

    /**
     * Queues a frame without a reservation (it holds no slot and counts no
     * bytes). For defensive use only; normal traffic is reserved.
     *
     * @param priority The message priority; null means NORMAL.
     * @param frame The frame to send. Must not be null.
     * @param written Completed with the outcome of the write; may be null.
     */
    void submitUnreserved(final UOctet priority, final ByteBuffer frame,
            final Exchange exchange, final CompletableFuture<Void> written) {
        offer(priority, frame, exchange, -1, written);
    }

    /**
     * Reserves a slot (blocking while the class is full) and queues the frame.
     *
     * @param priority The message priority; null means NORMAL.
     * @param frame The frame to send. Must not be null.
     * @throws MALException If interrupted while waiting, or if closed.
     */
    public void enqueue(final UOctet priority, final ByteBuffer frame) throws MALException {
        final int c = reserve(priority, -1);
        submit(c, priority, frame, null);
    }

    /**
     * @param reservedClass A class.
     * @return The bytes the class has queued and not yet written.
     */
    long queuedBytes(final int reservedClass) {
        synchronized (byteLocks[reservedClass]) {
            return queuedBytes[reservedClass];
        }
    }

    /**
     * Stops the writer after draining what is already queued. Senders blocked in
     * {@link #reserve} fail with an exception.
     */
    public void close() {
        running = false;
        for (final Object lock : byteLocks) {
            synchronized (lock) {
                lock.notifyAll();
            }
        }
        if (Thread.currentThread() == writer) {
            // Closed from a write-completion callback: the writer drains the
            // queue and exits by itself; it must not wait for itself.
            return;
        }
        try {
            writer.join(TimeUnit.SECONDS.toMillis(5));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private void offer(final UOctet priority, final ByteBuffer frame, final Exchange exchange,
            final int reservedClass, final CompletableFuture<Void> written) {
        final UOctet effective = (priority != null) ? priority : Priority.NORMAL;
        final Item item = new Item(effective.getValue(), sequence.getAndIncrement(), frame,
                exchange, reservedClass, written);
        if (reservedClass >= 0) {
            addBytes(reservedClass, item.bytes);
        }
        if (!running) {
            abandon(item);
            return;
        }
        queue.put(item);
        // Closing raced with this offer and the writer has already gone: take
        // the frame back rather than leave its outcome pending for ever.
        if (!running && !writer.isAlive() && queue.remove(item)) {
            abandon(item);
        }
    }

    private void addBytes(final int c, final long bytes) {
        synchronized (byteLocks[c]) {
            queuedBytes[c] += bytes;
        }
    }

    private void releaseBytes(final int c, final long bytes) {
        final Object lock = byteLocks[c];
        synchronized (lock) {
            queuedBytes[c] -= bytes;
            lock.notifyAll();
        }
    }

    private void release(final Item item) {
        if (item.reservedClass >= 0) {
            releaseBytes(item.reservedClass, item.bytes);
            slots[item.reservedClass].release();
        }
    }

    private void abandon(final Item item) {
        release(item);
        if (item.written != null) {
            item.written.completeExceptionally(new MALException("Egress is closed"));
        }
    }

    private void drainLoop() {
        while (running || !queue.isEmpty()) {
            final Item item;
            try {
                item = queue.poll(POLL_MILLIS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                continue;
            }
            if (item == null) {
                continue;
            }
            try {
                link.send(item.frame, item.exchange);
                if (item.written != null) {
                    item.written.complete(null);
                }
            } catch (MALException | RuntimeException ex) {
                LOGGER.log(Level.WARNING, "Egress write failed", ex);
                if (item.written != null) {
                    item.written.completeExceptionally(ex);
                }
            } finally {
                release(item);
            }
        }
    }

    /**
     * A queued frame: higher priority first, then FIFO by submission sequence.
     */
    private static final class Item {

        private final int priority;
        private final long sequence;
        private final ByteBuffer frame;
        private final Exchange exchange;
        private final long bytes;
        private final int reservedClass;
        private final CompletableFuture<Void> written;

        Item(final int priority, final long sequence, final ByteBuffer frame,
                final Exchange exchange, final int reservedClass,
                final CompletableFuture<Void> written) {
            this.priority = priority;
            this.sequence = sequence;
            this.frame = frame;
            this.exchange = exchange;
            this.bytes = frame.remaining();
            this.reservedClass = reservedClass;
            this.written = written;
        }
    }

    private static final Comparator<Item> ITEM_ORDER = new Comparator<Item>() {
        @Override
        public int compare(final Item a, final Item b) {
            if (a.priority != b.priority) {
                return Integer.compare(b.priority, a.priority); // higher priority first
            }
            return Long.compare(a.sequence, b.sequence);        // FIFO within a priority
        }
    };
}

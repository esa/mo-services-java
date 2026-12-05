/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Transport Testbed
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
package esa.mo.testbed.transport.emulation;

import esa.mo.testbed.transport.adapter.TransportAdapter;
import esa.mo.testbed.transport.adapter.TransportNode;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.DelayQueue;
import java.util.concurrent.Delayed;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;

/**
 * Wraps any adapter so that its links behave like a link with the given
 * {@link LinkConditions}. The wrapped transport is unaware of it.
 *
 * <p>
 * Each direction of a link is shaped where it naturally applies: the line rate
 * on the sending side (a send blocks for the frame's transmission time, one
 * frame at a time per link, as on a real line), and delay, jitter, loss,
 * duplication and reordering on the receiving side, before frames reach the
 * node's sink. Every frame therefore passes each condition exactly once.
 *
 * <p>
 * The declared capabilities follow the conditions: loss removes
 * {@code RELIABLE}; reordering or duplication removes {@code ORDERED}.
 *
 * <p>
 * When frames are delayed, each node delivers them, and link closures, from one
 * delivery thread in delivery-time order; a closure is delivered after the
 * frames that arrived before it. Without delay, delivery stays on the
 * transport's own thread. A node holds at most {@value #MAX_HELD_FRAMES}
 * delayed frames; beyond that the transport's receiving thread waits, so a
 * delay without a bandwidth limit cannot hold unbounded data.
 */
public final class EmulatedAdapter implements TransportAdapter {

    /**
     * The delayed frames a node holds before the transport's receiving thread
     * has to wait.
     */
    public static final int MAX_HELD_FRAMES = 65536;

    private static final Logger LOGGER = Logger.getLogger(EmulatedAdapter.class.getName());

    private final TransportAdapter inner;
    private final LinkConditions conditions;
    private final List<EmulatedNode> nodes = new CopyOnWriteArrayList<EmulatedNode>();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong duplicated = new AtomicLong();
    private final AtomicLong reordered = new AtomicLong();
    private final AtomicLong transmissionWaitNanos = new AtomicLong();

    /**
     * @param inner The transport to wrap.
     * @param conditions The conditions to impose.
     */
    public EmulatedAdapter(final TransportAdapter inner, final LinkConditions conditions) {
        this.inner = inner;
        this.conditions = conditions;
    }

    /**
     * @return The conditions imposed.
     */
    public LinkConditions conditions() {
        return conditions;
    }

    /**
     * @return The wrapped adapter.
     */
    public TransportAdapter inner() {
        return inner;
    }

    @Override
    public String name() {
        return inner.name() + "+emulated";
    }

    @Override
    public TransportNode openNode(final InboundSink sink) throws Exception {
        final EmulatedNode node = new EmulatedNode(sink);
        node.open();
        nodes.add(node);
        return node;
    }

    /**
     * Cuts every open link of every node, as a link outage would: the wrapped
     * links are closed, so both sides see the closure the transport reports.
     */
    public void disconnectAll() {
        for (final EmulatedNode node : nodes) {
            node.disconnectAll();
        }
    }

    @Override
    public ByteBuffer frame(final ByteBuffer payload) {
        return inner.frame(payload);
    }

    @Override
    public ByteBuffer payload(final ByteBuffer frame) {
        return inner.payload(frame);
    }

    @Override
    public URI unreachableAddress() {
        return inner.unreachableAddress();
    }

    @Override
    public boolean reportsPeerClose() {
        return inner.reportsPeerClose();
    }

    /**
     * The wrapped transport's metrics, plus the emulator's counters.
     */
    @Override
    public Map<String, Double> metrics() {
        final Map<String, Double> metrics = new LinkedHashMap<String, Double>(inner.metrics());
        metrics.put("emulator.framesDropped", (double) dropped.get());
        metrics.put("emulator.framesDuplicated", (double) duplicated.get());
        metrics.put("emulator.framesReordered", (double) reordered.get());
        metrics.put("emulator.transmissionWaitMillis", transmissionWaitNanos.get() / 1e6);
        return metrics;
    }

    /**
     * One wrapped node: its driver, and the receiving side of its links.
     */
    private final class EmulatedNode implements TransportNode, LinkDriver, InboundSink {

        private final Map<Link, EmulatedLink> links = new ConcurrentHashMap<Link, EmulatedLink>();
        private final SplittableRandom random;
        private final DelayQueue<Delivery> pending = new DelayQueue<Delivery>();
        private final AtomicLong order = new AtomicLong();
        private final Semaphore held = new Semaphore(MAX_HELD_FRAMES);
        private volatile InboundSink target;
        private volatile boolean closed;
        private TransportNode innerNode;
        private Thread deliveryThread;

        EmulatedNode(final InboundSink target) {
            this.target = target;
            this.random = new SplittableRandom(conditions.seed() + nodes.size());
        }

        void open() throws Exception {
            if (conditions.delays()) {
                deliveryThread = new Thread(this::deliveryLoop, "emulated-delivery");
                deliveryThread.setDaemon(true);
                deliveryThread.start();
            }
            try {
                innerNode = inner.openNode(this);
            } catch (Exception ex) {
                stopDelivery();
                throw ex;
            }
        }

        // ------------------------------------------------------------- node

        @Override
        public LinkDriver driver() {
            return this;
        }

        @Override
        public URI address() {
            return innerNode.address();
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            nodes.remove(this);
            innerNode.close();
            stopDelivery();
        }

        void disconnectAll() {
            for (final EmulatedLink link : new ArrayList<EmulatedLink>(links.values())) {
                link.inner.close();
            }
        }

        // ----------------------------------------------------------- driver

        @Override
        public String protocol() {
            return innerNode.driver().protocol();
        }

        @Override
        public CapabilitySet capabilities() {
            final EnumSet<Capability> set = EnumSet.noneOf(Capability.class);
            set.addAll(innerNode.driver().capabilities().asSet());
            if (conditions.lossRate() > 0) {
                set.remove(Capability.RELIABLE);
            }
            if (conditions.reorderRate() > 0 || conditions.duplicateRate() > 0) {
                set.remove(Capability.ORDERED);
            }
            return CapabilitySet.of(set.toArray(new Capability[0]));
        }

        @Override
        public Link connect(final URI remote, final Map<String, ?> properties) throws MALException {
            return wrap(innerNode.driver().connect(remote, properties));
        }

        @Override
        public void listen(final InboundSink sink) {
            this.target = sink;
        }

        private EmulatedLink wrap(final Link link) {
            return links.computeIfAbsent(link, EmulatedLink::new);
        }

        // ------------------------------------------------- receiving side

        @Override
        public void onFrame(final Link innerLink, final ByteBuffer frame) {
            final EmulatedLink link = wrap(innerLink);
            final boolean lose;
            final boolean duplicate;
            final boolean holdBack;
            final long jitter;
            synchronized (random) {
                lose = conditions.lossRate() > 0 && random.nextDouble() < conditions.lossRate();
                duplicate = conditions.duplicateRate() > 0
                        && random.nextDouble() < conditions.duplicateRate();
                holdBack = conditions.reorderRate() > 0
                        && random.nextDouble() < conditions.reorderRate();
                jitter = (conditions.jitterNanos() > 0)
                        ? random.nextLong(conditions.jitterNanos() + 1) : 0;
            }
            if (lose) {
                dropped.incrementAndGet();
                return;
            }
            final int copies = duplicate ? 2 : 1;
            if (duplicate) {
                duplicated.incrementAndGet();
            }
            for (int i = 0; i < copies; i++) {
                final ByteBuffer copy = frame.duplicate();
                if (!conditions.delays()) {
                    deliverFrame(link, copy);
                } else {
                    if (holdBack && i == 0) {
                        reordered.incrementAndGet();
                    }
                    schedule(link, copy, jitter, holdBack && i == 0);
                }
            }
        }

        @Override
        public void onClosed(final Link innerLink) {
            // Wrapped even if no frame arrived on it, so every closure the
            // transport reports reaches the node's sink.
            final EmulatedLink link = wrap(innerLink);
            if (!conditions.delays()) {
                deliverClosed(link);
            } else {
                schedule(link, null, 0, false);
            }
        }

        /**
         * Queues a frame (or, with a null frame, the link's closure) for
         * delivery after the delay. Frames that are not held back never
         * overtake earlier frames of the same link.
         */
        private void schedule(final EmulatedLink link, final ByteBuffer frame, final long jitter,
                final boolean holdBack) {
            if (frame != null) {
                try {
                    held.acquire();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            final long now = System.nanoTime();
            long at = now + conditions.delayNanos() + jitter;
            synchronized (link) {
                if (holdBack) {
                    at += conditions.reorderExtraNanos();
                } else {
                    at = Math.max(at, link.lastDeliveryAt);
                    link.lastDeliveryAt = at;
                }
            }
            pending.add(new Delivery(link, frame, at, order.getAndIncrement()));
        }

        private void deliveryLoop() {
            while (true) {
                final Delivery next;
                try {
                    next = pending.take();
                } catch (InterruptedException ex) {
                    return;
                }
                if (next.link == null) {
                    return;
                }
                if (next.frame != null) {
                    held.release();
                    deliverFrame(next.link, next.frame);
                } else {
                    deliverClosed(next.link);
                }
            }
        }

        private void deliverFrame(final EmulatedLink link, final ByteBuffer frame) {
            final InboundSink sink = target;
            try {
                sink.onFrame(link, frame);
            } catch (RuntimeException ex) {
                LOGGER.log(Level.WARNING, "Inbound sink failed", ex);
            }
        }

        private void deliverClosed(final EmulatedLink link) {
            links.remove(link.inner);
            try {
                target.onClosed(link);
            } catch (RuntimeException ex) {
                LOGGER.log(Level.WARNING, "Link-closed handler failed", ex);
            }
        }

        private void stopDelivery() {
            if (deliveryThread != null) {
                // A sentinel with no link ends the loop once it is due.
                pending.add(new Delivery(null, null, System.nanoTime(), Long.MAX_VALUE));
                if (Thread.currentThread() != deliveryThread) {
                    try {
                        deliveryThread.join(TimeUnit.SECONDS.toMillis(5));
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        }
    }

    /**
     * The sending side of one direction of a link: enforces the line rate.
     */
    private final class EmulatedLink implements Link {

        private final Link inner;
        private final Object line = new Object();
        private long nextFreeAt;
        private long lastDeliveryAt;

        EmulatedLink(final Link inner) {
            this.inner = inner;
        }

        @Override
        public void send(final ByteBuffer frame) throws MALException {
            final long rate = conditions.bandwidthBitsPerSecond();
            if (rate <= 0) {
                inner.send(frame);
                return;
            }
            synchronized (line) {
                final long now = System.nanoTime();
                final long start = Math.max(now, nextFreeAt);
                final long transmission = (long) (frame.remaining() * 8.0 * 1e9 / rate);
                nextFreeAt = start + transmission;
                final long waitStart = System.nanoTime();
                waitUntil(nextFreeAt);
                transmissionWaitNanos.addAndGet(System.nanoTime() - waitStart);
                inner.send(frame);
            }
        }

        @Override
        public URI remote() {
            return inner.remote();
        }

        @Override
        public void close() {
            inner.close();
        }

        @Override
        public String toString() {
            return "emulated(" + inner + ")";
        }
    }

    private static void waitUntil(final long deadline) {
        long remaining;
        while ((remaining = deadline - System.nanoTime()) > 0) {
            LockSupport.parkNanos(remaining);
            if (Thread.interrupted()) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * A frame, or a closure, due for delivery at a given time.
     */
    private static final class Delivery implements Delayed {

        private final EmulatedLink link;
        private final ByteBuffer frame;
        private final long at;
        private final long order;

        Delivery(final EmulatedLink link, final ByteBuffer frame, final long at, final long order) {
            this.link = link;
            this.frame = frame;
            this.at = at;
            this.order = order;
        }

        @Override
        public long getDelay(final TimeUnit unit) {
            return unit.convert(at - System.nanoTime(), TimeUnit.NANOSECONDS);
        }

        @Override
        public int compareTo(final Delayed other) {
            final Delivery that = (Delivery) other;
            if (at != that.at) {
                return (at - that.at < 0) ? -1 : 1;
            }
            return Long.compare(order, that.order);
        }
    }
}

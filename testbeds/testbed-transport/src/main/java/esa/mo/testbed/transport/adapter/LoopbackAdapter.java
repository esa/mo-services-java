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
package esa.mo.testbed.transport.adapter;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
 * An in-memory transport within one JVM: the reference adapter and driver.
 *
 * <p>
 * It serves two purposes: a minimal, complete example of a {@link LinkDriver}
 * and its adapter for transport authors, and a transport with no I/O cost, so
 * the harness's own overhead and the chain's cost can be measured in
 * isolation.
 *
 * <p>
 * A link is a pair of ends. A frame sent on one end is copied and delivered to
 * the other end's driver on that end's own delivery thread, in order. Each end
 * queues at most {@value LoopbackLink#QUEUE_FRAMES} frames; a sender facing a
 * full queue waits, as a socket's sender waits for its peer to read. Closing
 * either end closes both, and each side's sink is told once, after the frames
 * already delivered to it.
 */
public final class LoopbackAdapter implements TransportAdapter {

    private static final String SCHEME = "loop://";
    private static final Map<String, LoopbackDriver> NODES
            = new ConcurrentHashMap<String, LoopbackDriver>();
    private static final AtomicInteger NEXT_NODE = new AtomicInteger();

    @Override
    public String name() {
        return "loopback";
    }

    @Override
    public TransportNode openNode(final InboundSink sink) {
        final LoopbackDriver driver = new LoopbackDriver(
                new URI(SCHEME + "node-" + NEXT_NODE.incrementAndGet()));
        driver.listen(sink);
        NODES.put(driver.address.getValue(), driver);
        return new TransportNode() {
            @Override
            public LinkDriver driver() {
                return driver;
            }

            @Override
            public URI address() {
                return driver.address;
            }

            @Override
            public void close() {
                driver.close();
            }
        };
    }

    @Override
    public ByteBuffer frame(final ByteBuffer payload) {
        return payload.duplicate();
    }

    @Override
    public ByteBuffer payload(final ByteBuffer frame) {
        return frame.duplicate();
    }

    @Override
    public URI unreachableAddress() {
        return new URI(SCHEME + "nowhere");
    }

    @Override
    public boolean reportsPeerClose() {
        return true;
    }

    /**
     * The in-memory driver.
     */
    static final class LoopbackDriver implements LinkDriver {

        private static final CapabilitySet CAPABILITIES = CapabilitySet.of(Capability.ORDERED,
                Capability.RELIABLE, Capability.DUPLEX, Capability.FRAMED);

        private final URI address;
        private final Set<LoopbackLink> links = ConcurrentHashMap.newKeySet();
        private volatile InboundSink sink;
        private volatile boolean closed;

        LoopbackDriver(final URI address) {
            this.address = address;
        }

        @Override
        public String protocol() {
            return "loopback";
        }

        @Override
        public CapabilitySet capabilities() {
            return CAPABILITIES;
        }

        @Override
        public Link connect(final URI remote, final Map<String, ?> properties) throws MALException {
            if (closed) {
                throw new MALException("Loopback driver " + address + " is closed");
            }
            final LoopbackDriver target = (remote != null) ? NODES.get(remote.getValue()) : null;
            if (target == null || target.closed) {
                throw new MALException("No loopback node at " + remote);
            }
            final LoopbackLink near = new LoopbackLink(this, remote);
            final LoopbackLink far = new LoopbackLink(target, address);
            near.peer = far;
            far.peer = near;
            links.add(near);
            target.links.add(far);
            if (target.closed) {
                // The target closed while the pair was being made.
                near.close();
                throw new MALException("Loopback node " + remote + " closed");
            }
            return near;
        }

        @Override
        public void listen(final InboundSink inbound) {
            this.sink = inbound;
        }

        @Override
        public void close() {
            closed = true;
            NODES.remove(address.getValue(), this);
            for (final LoopbackLink link : new ArrayList<LoopbackLink>(links)) {
                link.close();
            }
        }
    }

    /**
     * One end of an in-memory link.
     */
    static final class LoopbackLink implements Link {

        static final int QUEUE_FRAMES = 1024;

        private static final Logger LOGGER = Logger.getLogger(LoopbackLink.class.getName());

        private final LoopbackDriver owner;
        private final URI remote;
        private final ThreadPoolExecutor delivery;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final AtomicBoolean closeReported = new AtomicBoolean(false);
        private volatile LoopbackLink peer;

        LoopbackLink(final LoopbackDriver owner, final URI remote) {
            this.owner = owner;
            this.remote = remote;
            this.delivery = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<Runnable>(QUEUE_FRAMES), r -> {
                final Thread thread = new Thread(r, "loopback-delivery-" + owner.address.getValue());
                thread.setDaemon(true);
                return thread;
            }, LoopbackLink::waitForRoom);
        }

        @Override
        public void send(final ByteBuffer frame) throws MALException {
            if (closed.get()) {
                throw new MALException("Loopback link to " + remote + " is closed");
            }
            final byte[] copy = new byte[frame.remaining()];
            frame.duplicate().get(copy);
            peer.arrive(copy);
        }

        private void arrive(final byte[] bytes) throws MALException {
            if (closed.get()) {
                throw new MALException("Loopback peer " + owner.address + " is closed");
            }
            try {
                delivery.execute(() -> {
                    final InboundSink sink = owner.sink;
                    // A frame that raced with close() is dropped rather than
                    // delivered after the closure was reported.
                    if (sink != null && !closeReported.get()) {
                        try {
                            sink.onFrame(this, ByteBuffer.wrap(bytes));
                        } catch (RuntimeException ex) {
                            LOGGER.log(Level.WARNING, "Inbound sink failed", ex);
                        }
                    }
                });
            } catch (RejectedExecutionException ex) {
                throw new MALException("Loopback peer " + owner.address + " is closed", ex);
            }
        }

        /**
         * Back-pressure: a sender facing a full queue waits for room, unless
         * the link closes.
         */
        private static void waitForRoom(final Runnable task, final ThreadPoolExecutor executor) {
            try {
                while (!executor.isShutdown()) {
                    if (executor.getQueue().offer(task, 50, TimeUnit.MILLISECONDS)) {
                        return;
                    }
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            throw new RejectedExecutionException("Loopback link closed");
        }

        @Override
        public URI remote() {
            return remote;
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            owner.links.remove(this);
            try {
                // Reported after the frames already queued for this end.
                delivery.execute(this::reportClosed);
            } catch (RejectedExecutionException ex) {
                reportClosed();
            }
            delivery.shutdown();
            final LoopbackLink other = peer;
            if (other != null) {
                other.close();
            }
        }

        private void reportClosed() {
            final InboundSink sink = owner.sink;
            if (sink != null && closeReported.compareAndSet(false, true)) {
                try {
                    sink.onClosed(this);
                } catch (RuntimeException ex) {
                    LOGGER.log(Level.WARNING, "Link-closed handler failed", ex);
                }
            }
        }
    }
}

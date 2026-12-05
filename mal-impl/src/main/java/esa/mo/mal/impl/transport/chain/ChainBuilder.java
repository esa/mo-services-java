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
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;
import org.ccsds.moims.mo.mal.transport.chain.Stage;

/**
 * Assembles a {@link Chain} over a {@link LinkDriver}. Stages are added in
 * downward order (the order a sent message traverses, top first). At
 * {@link #build()} the builder resolves capabilities bottom-up: each stage's
 * {@link Stage#requires() required} capabilities must be provided by the link
 * plus every stage below it, otherwise the build fails. It then opens the link,
 * constructs the chain and wires the driver's inbound sink to the chain.
 */
public final class ChainBuilder {

    private static final Logger LOGGER = Logger.getLogger(ChainBuilder.class.getName());

    private final LinkDriver driver;
    private final Link existingLink;
    private final CapabilitySet existingCapabilities;
    private final List<Stage> stages = new ArrayList<Stage>();
    private final Map<String, Object> properties = new HashMap<String, Object>();
    private URI remote;
    private Inbound malDelivery;
    private Executor pool;
    private int egressCapacity = PriorityEgress.DEFAULT_FRAMES_PER_CLASS;
    private long egressBytes = PriorityEgress.DEFAULT_BYTES_PER_CLASS;
    private boolean directDelivery;

    private ChainBuilder(final LinkDriver driver, final Link existingLink,
            final CapabilitySet existingCapabilities) {
        this.driver = driver;
        this.existingLink = existingLink;
        this.existingCapabilities = existingCapabilities;
    }

    /**
     * @param driver The link driver to build over. Must not be null.
     * @return A new builder.
     */
    public static ChainBuilder over(final LinkDriver driver) {
        if (driver == null) {
            throw new IllegalArgumentException("driver must not be null");
        }
        return new ChainBuilder(driver, null, null);
    }

    /**
     * Builds over a link that is already open — for example one a server
     * accepted. The builder neither connects nor registers an inbound sink: the
     * caller owns the link and feeds its frames to
     * {@link Chain#inbound(Link, ByteBuffer)}.
     *
     * @param link The open link. Must not be null.
     * @param capabilities The capabilities of the link's driver. Must not be
     * null.
     * @return A new builder.
     */
    public static ChainBuilder overLink(final Link link, final CapabilitySet capabilities) {
        if (link == null || capabilities == null) {
            throw new IllegalArgumentException("link and capabilities must not be null");
        }
        return new ChainBuilder(null, link, capabilities);
    }

    /**
     * @param remote The peer URI to connect to. Must not be null.
     * @return This builder.
     */
    public ChainBuilder connectingTo(final URI remote) {
        this.remote = remote;
        return this;
    }

    /**
     * @param props Transport-specific properties, merged into the connect
     * properties. Must not be null.
     * @return This builder.
     */
    public ChainBuilder with(final Map<String, ?> props) {
        this.properties.putAll(props);
        return this;
    }

    /**
     * Adds a stage below the stages added so far (next in downward order).
     *
     * @param stage The stage to add. Must not be null.
     * @return This builder.
     */
    public ChainBuilder stage(final Stage stage) {
        if (stage == null) {
            throw new IllegalArgumentException("stage must not be null");
        }
        this.stages.add(stage);
        return this;
    }

    /**
     * Adds several stages, in downward order.
     *
     * @param toAdd The stages to add. Must not be null and must not contain null.
     * @return This builder.
     */
    public ChainBuilder stages(final Stage... toAdd) {
        for (final Stage s : toAdd) {
            stage(s);
        }
        return this;
    }

    /**
     * @param malDelivery Where fully processed inbound exchanges are delivered
     * (the MAL side). Must not be null.
     * @return This builder.
     */
    public ChainBuilder deliveringTo(final Inbound malDelivery) {
        this.malDelivery = malDelivery;
        return this;
    }

    /**
     * Sets the number of in-flight outbound frames per priority class before
     * {@code send} blocks for that class (back-pressure). Defaults to
     * {@value PriorityEgress#DEFAULT_FRAMES_PER_CLASS}.
     *
     * @param capacity The frames per class. Must be positive.
     * @return This builder.
     */
    public ChainBuilder egressCapacity(final int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.egressCapacity = capacity;
        return this;
    }

    /**
     * Sets the bytes each priority class may hold queued before {@code send}
     * blocks for that class: a high-water mark, since a message's size is known
     * only once encoded (see {@link PriorityEgress}). Defaults to 4 MiB.
     *
     * @param bytes The bytes per class. Must be positive.
     * @return This builder.
     */
    public ChainBuilder egressBytes(final long bytes) {
        if (bytes <= 0) {
            throw new IllegalArgumentException("bytes must be positive");
        }
        this.egressBytes = bytes;
        return this;
    }

    /**
     * Delivers inbound messages on the thread that runs the upward path (the
     * link's reader, as no worker pool may be configured), instead of on the
     * chain's own delivery thread — saving a thread hand-off per message.
     *
     * <p>
     * Only for a delivery target that merely hands messages off (for example to
     * an executor) and never blocks or runs consumer code: such code on the
     * reader thread would stall reception of the link. Not allowed together
     * with {@link #scheduler}, where a blocked delivery could starve the worker
     * pool.
     *
     * @return This builder.
     */
    public ChainBuilder directDelivery() {
        this.directDelivery = true;
        return this;
    }

    /**
     * Runs stage work on the given thread pool, in both directions: STATELESS
     * and SHARED_READ_ONLY stages run in parallel across messages, while each
     * CHANNEL_SERIAL stage is serialised in sequence order. The chain restores
     * its own per-channel order at the egress and delivery boundaries, so
     * parallelism never reorders a flow.
     *
     * @param pool The executor to run stage work on. Must not be null.
     * @return This builder.
     */
    public ChainBuilder scheduler(final Executor pool) {
        if (pool == null) {
            throw new IllegalArgumentException("pool must not be null");
        }
        this.pool = pool;
        return this;
    }

    /**
     * Resolves capabilities, opens the link and assembles the chain.
     *
     * @return The assembled chain.
     * @throws MALException If a required capability is missing or the link
     * cannot be opened.
     */
    public Chain build() throws MALException {
        if (malDelivery == null) {
            throw new IllegalStateException("a MAL delivery target is required");
        }
        if (directDelivery && pool != null) {
            throw new IllegalStateException("direct delivery cannot be combined with a worker "
                    + "pool: a blocked delivery could starve the pool");
        }
        resolveCapabilities();

        if (existingLink != null) {
            return new Chain(stages, existingLink, existingCapabilities, malDelivery, pool,
                    egressCapacity, egressBytes, directDelivery);
        }

        // Register the inbound sink before opening the link: on a real transport
        // the peer may answer before connect() returns, and a frame must not be
        // lost for want of a sink. The sink waits until the chain exists.
        final PendingChain pending = new PendingChain();
        driver.listen(pending);
        final Link link = driver.connect(remote, properties);
        final Chain chain = new Chain(stages, link, driver.capabilities(), malDelivery, pool,
                egressCapacity, egressBytes, directDelivery);
        pending.set(chain);
        return chain;
    }

    private CapabilitySet linkCapabilities() {
        return (existingLink != null) ? existingCapabilities : driver.capabilities();
    }

    /**
     * An inbound sink registered before the chain exists; frames that arrive
     * during assembly wait (briefly) for it rather than being dropped.
     */
    private static final class PendingChain implements InboundSink {

        private final CountDownLatch ready = new CountDownLatch(1);
        private volatile Chain chain;

        void set(final Chain chain) {
            this.chain = chain;
            ready.countDown();
        }

        @Override
        public void onFrame(final Link source, final ByteBuffer frame) {
            try {
                if (!ready.await(10, TimeUnit.SECONDS)) {
                    LOGGER.warning("Chain not assembled in time; dropping an inbound frame");
                    return;
                }
                chain.inbound(source, frame);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (MALException | RuntimeException ex) {
                // Never propagate into the transport's reader thread.
                LOGGER.log(Level.WARNING, "Inbound chain processing failed", ex);
            }
        }
    }

    /**
     * Verifies, from the bottom up, that every stage's required capabilities are
     * provided by the link plus the stages below it.
     */
    private void resolveCapabilities() throws MALException {
        final EnumSet<Capability> provided = EnumSet.noneOf(Capability.class);
        provided.addAll(linkCapabilities().asSet());
        for (int i = stages.size() - 1; i >= 0; i--) {
            final Stage stage = stages.get(i);
            if (!provided.containsAll(stage.requires().asSet())) {
                final EnumSet<Capability> missing = EnumSet.copyOf(stage.requires().asSet());
                missing.removeAll(provided);
                throw new MALException("Stage " + stage.getClass().getName()
                        + " requires capabilities not provided below it: " + missing
                        + " (available below: " + Collections.unmodifiableSet(provided) + ")");
            }
            provided.addAll(stage.provides().asSet());
        }
    }
}

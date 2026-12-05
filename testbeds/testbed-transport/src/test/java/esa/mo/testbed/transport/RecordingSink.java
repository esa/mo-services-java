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
package esa.mo.testbed.transport;

import esa.mo.testbed.transport.adapter.TransportAdapter;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;

/**
 * An inbound sink that records every frame's test bytes and counts each link's
 * closures.
 */
final class RecordingSink implements InboundSink {

    /**
     * One received frame.
     */
    static final class Received {

        final Link link;
        final byte[] bytes;
        final long atNanos;
        final long order;

        Received(final Link link, final byte[] bytes, final long atNanos, final long order) {
            this.link = link;
            this.bytes = bytes;
            this.atNanos = atNanos;
            this.order = order;
        }
    }

    private final TransportAdapter adapter;
    private final BlockingQueue<Received> frames = new LinkedBlockingQueue<Received>();
    private final Map<Link, AtomicInteger> closures = new ConcurrentHashMap<Link, AtomicInteger>();
    private final BlockingQueue<Link> closedLinks = new LinkedBlockingQueue<Link>();
    private final Map<Link, Long> closureOrder = new ConcurrentHashMap<Link, Long>();
    private final AtomicLong events = new AtomicLong();
    private volatile BiConsumer<Link, byte[]> onEachFrame;

    RecordingSink(final TransportAdapter adapter) {
        this.adapter = adapter;
    }

    /**
     * @param action Called for every frame, on the delivering thread, before it
     * is recorded.
     */
    void onEachFrame(final BiConsumer<Link, byte[]> action) {
        this.onEachFrame = action;
    }

    @Override
    public void onFrame(final Link link, final ByteBuffer frame) {
        final ByteBuffer payload = adapter.payload(frame);
        final byte[] bytes = new byte[payload.remaining()];
        payload.get(bytes);
        final BiConsumer<Link, byte[]> action = onEachFrame;
        if (action != null) {
            action.accept(link, bytes);
        }
        frames.add(new Received(link, bytes, System.nanoTime(), events.getAndIncrement()));
    }

    @Override
    public void onClosed(final Link link) {
        closureOrder.putIfAbsent(link, events.getAndIncrement());
        closures.computeIfAbsent(link, l -> new AtomicInteger()).incrementAndGet();
        closedLinks.add(link);
    }

    /**
     * @return The next frame, or null if none arrives within the timeout.
     */
    Received next(final long timeout, final TimeUnit unit) throws InterruptedException {
        return frames.poll(timeout, unit);
    }

    /**
     * @return The next link reported closed, or null within the timeout.
     */
    Link nextClosed(final long timeout, final TimeUnit unit) throws InterruptedException {
        return closedLinks.poll(timeout, unit);
    }

    /**
     * @return How often the given link was reported closed.
     */
    int closures(final Link link) {
        final AtomicInteger count = closures.get(link);
        return (count != null) ? count.get() : 0;
    }

    /**
     * @return The position of the link's first closure among all events this
     * sink recorded (frames and closures), or -1 if it was not closed.
     */
    long closureOrder(final Link link) {
        final Long order = closureOrder.get(link);
        return (order != null) ? order : -1;
    }

    /**
     * @return The highest number of closures reported for any one link.
     */
    int maxClosuresPerLink() {
        int max = 0;
        for (final AtomicInteger count : closures.values()) {
            max = Math.max(max, count.get());
        }
        return max;
    }
}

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
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.ConcurrencyClass;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import org.ccsds.moims.mo.mal.transport.chain.Outbound;
import org.ccsds.moims.mo.mal.transport.chain.Stage;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/**
 * Harder end-to-end concurrency tests for the scheduled chain, covering both
 * directions, multiple serial stages, and concurrent senders.
 */
public class ChainConcurrencyTest {

    private static final int MESSAGES = 2000;
    private static final int THREADS = 8;

    /**
     * With a single producer and scramblers on both directions, a CHANNEL_SERIAL
     * stage sees messages in order and alone on the way down <em>and</em> on the
     * way up, and the MAL receives every message in send order. This exercises
     * the ingress-ticket down gate, the inbound-ticket up gate, the ordered
     * egress and the ordered delivery together.
     */
    @Test
    public void strictOrderingBothDirectionsEndToEnd() throws Exception {
        final RecordingSerialStage serial = new RecordingSerialStage();
        final List<Integer> delivered = Collections.synchronizedList(new ArrayList<Integer>());
        final CountDownLatch done = new CountDownLatch(MESSAGES);
        final ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            final Chain chain = ChainBuilder.over(new LoopbackLinkDriver())
                    .stage(new ScramblingStage())  // scramble above the serial stage
                    .stage(serial)                 // CHANNEL_SERIAL under test
                    .stage(new ScramblingStage())  // scramble below it (for the up path)
                    .stage(new IntCodecStage())
                    .scheduler(pool)
                    .deliveringTo(new Inbound() {
                        @Override
                        public void deliver(final Exchange exchange) {
                            delivered.add((Integer) exchange.body());
                            done.countDown();
                        }
                    })
                    .build();

            for (int i = 0; i < MESSAGES; i++) {
                chain.send(chain.outbound(null, Integer.valueOf(i)));
            }
            assertTrue("timed out", done.await(60, TimeUnit.SECONDS));
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }

        assertEquals("no overlap on the down path", 0, serial.downOverlaps.get());
        assertEquals("no overlap on the up path", 0, serial.upOverlaps.get());
        assertOrdered("down path ticket order", serial.downSeen);
        assertOrdered("up path ticket order", serial.upSeen);
        assertOrdered("MAL delivery order", delivered);
    }

    /**
     * Two CHANNEL_SERIAL stages in the same chain are each independently
     * serialized and fed in order.
     */
    @Test
    public void multipleSerialStagesComposeInOrder() throws Exception {
        final RecordingSerialStage first = new RecordingSerialStage();
        final RecordingSerialStage second = new RecordingSerialStage();
        final CountDownLatch done = new CountDownLatch(MESSAGES);
        final ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            final Chain chain = ChainBuilder.over(new LoopbackLinkDriver())
                    .stage(new ScramblingStage())
                    .stage(first)
                    .stage(new ScramblingStage())
                    .stage(second)
                    .stage(new IntCodecStage())
                    .scheduler(pool)
                    .deliveringTo(new Inbound() {
                        @Override
                        public void deliver(final Exchange exchange) {
                            done.countDown();
                        }
                    })
                    .build();

            for (int i = 0; i < MESSAGES; i++) {
                chain.send(chain.outbound(null, Integer.valueOf(i)));
            }
            assertTrue("timed out", done.await(60, TimeUnit.SECONDS));
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }

        assertEquals(0, first.downOverlaps.get());
        assertEquals(0, second.downOverlaps.get());
        assertOrdered("first serial stage", first.downSeen);
        assertOrdered("second serial stage", second.downSeen);
    }

    /**
     * Many concurrent senders through a scheduled chain with a CHANNEL_SERIAL
     * stage: every distinct message is delivered exactly once, and the serial
     * stage is never entered concurrently. (Ticket order is non-deterministic
     * relative to payloads here, so only the no-loss and no-overlap invariants
     * are asserted.)
     */
    @Test
    public void concurrentSendersNoLossNoOverlap() throws Exception {
        final RecordingSerialStage serial = new RecordingSerialStage();
        final Set<Integer> delivered = new CopyOnWriteArraySet<Integer>();
        final AtomicInteger deliveredCount = new AtomicInteger(0);
        final CountDownLatch done = new CountDownLatch(MESSAGES);
        final ExecutorService workers = Executors.newFixedThreadPool(THREADS);
        final ExecutorService senders = Executors.newFixedThreadPool(THREADS);
        try {
            final Chain chain = ChainBuilder.over(new LoopbackLinkDriver())
                    .stage(serial)
                    .stage(new IntCodecStage())
                    .scheduler(workers)
                    .deliveringTo(new Inbound() {
                        @Override
                        public void deliver(final Exchange exchange) {
                            delivered.add((Integer) exchange.body());
                            deliveredCount.incrementAndGet();
                            done.countDown();
                        }
                    })
                    .build();

            final CountDownLatch start = new CountDownLatch(1);
            for (int i = 0; i < MESSAGES; i++) {
                final Integer payload = Integer.valueOf(i);
                senders.submit(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            start.await();
                            chain.send(chain.outbound(null, payload));
                        } catch (InterruptedException | MALException ex) {
                            throw new RuntimeException(ex);
                        }
                    }
                });
            }
            start.countDown();
            assertTrue("timed out", done.await(60, TimeUnit.SECONDS));
        } finally {
            senders.shutdown();
            workers.shutdown();
            assertTrue(senders.awaitTermination(10, TimeUnit.SECONDS));
            assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS));
        }

        assertEquals("no message lost or duplicated", MESSAGES, deliveredCount.get());
        assertEquals("all distinct payloads delivered", MESSAGES, delivered.size());
        assertEquals("serial stage never entered concurrently", 0, serial.downOverlaps.get());
    }

    /**
     * A STATELESS stage really is run for several messages at once under the
     * pool — the design's parallelism claim, not just its correctness.
     */
    @Test
    public void statelessStagesRunInParallel() throws Exception {
        final ParallelismProbeStage probe = new ParallelismProbeStage();
        final CountDownLatch done = new CountDownLatch(MESSAGES);
        final ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            final Chain chain = ChainBuilder.over(new LoopbackLinkDriver())
                    .stage(probe)               // STATELESS, measures concurrency
                    .stage(new IntCodecStage())
                    .scheduler(pool)
                    .deliveringTo(new Inbound() {
                        @Override
                        public void deliver(final Exchange exchange) {
                            done.countDown();
                        }
                    })
                    .build();

            for (int i = 0; i < MESSAGES; i++) {
                chain.send(chain.outbound(null, Integer.valueOf(i)));
            }
            assertTrue("timed out", done.await(60, TimeUnit.SECONDS));
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }

        assertTrue("a STATELESS stage must run concurrently for multiple messages "
                + "(observed max " + probe.maxConcurrency.get() + ")",
                probe.maxConcurrency.get() > 1);
    }

    /**
     * A STATELESS stage that records the maximum number of messages that occupy
     * it simultaneously.
     */
    private static final class ParallelismProbeStage implements Stage {

        final AtomicInteger maxConcurrency = new AtomicInteger(0);
        private final AtomicInteger inFlight = new AtomicInteger(0);

        @Override
        public ConcurrencyClass concurrency() {
            return ConcurrencyClass.STATELESS;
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
            final int now = inFlight.incrementAndGet();
            int prevMax;
            while (now > (prevMax = maxConcurrency.get())) {
                maxConcurrency.compareAndSet(prevMax, now);
            }
            try {
                Thread.sleep(1);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            inFlight.decrementAndGet();
            next.forward(exchange);
        }

        @Override
        public void inbound(final Exchange exchange, final Inbound next) throws MALException {
            next.deliver(exchange);
        }
    }

    private static void assertOrdered(final String what, final List<Integer> seen) {
        assertEquals(what + ": count", MESSAGES, seen.size());
        for (int i = 0; i < MESSAGES; i++) {
            assertEquals(what + ": position " + i, Integer.valueOf(i), seen.get(i));
        }
    }
}

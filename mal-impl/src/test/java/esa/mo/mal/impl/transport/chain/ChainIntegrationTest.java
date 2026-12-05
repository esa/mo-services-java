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
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.ConcurrencyClass;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import org.ccsds.moims.mo.mal.transport.chain.Outbound;
import org.ccsds.moims.mo.mal.transport.chain.Priority;
import org.ccsds.moims.mo.mal.transport.chain.Stage;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/**
 * Integration tests for the assembled chain: priority egress, back-pressure,
 * end-to-end ordering over a reordering link, and the failure paths (drops,
 * failures, illegal splits, re-entrant sends) that would otherwise stall the
 * chain, leak egress capacity or deadlock. Timeouts turn a stall into a failure.
 */
public class ChainIntegrationTest {

    private static MALMessageHeader header(final int operation) {
        return new MALMessageHeader(new Identifier("maltcp://consumer"), null,
                new Identifier("maltcp://provider"), null, null, null, null, new UShort(4),
                new UShort(1), new UShort(operation), null, null, new NamedValueList());
    }

    // ---------------------------------------------------------- ordering

    /**
     * Over a link that shuffles delivery, the OrderingStage restores per-flow
     * order end to end (two interleaved flows, scheduled on a pool).
     */
    @Test(timeout = 60000)
    public void orderingStageRestoresOrderOverReorderingLink() throws Exception {
        final Map<Integer, List<Integer>> delivered = runOverShufflingLink(true);
        assertEquals(sequence(100), delivered.get(1));
        assertEquals(sequence(100), delivered.get(2));
    }

    /**
     * Control: without the OrderingStage the same link really does reorder, so
     * the test above is meaningful.
     */
    @Test(timeout = 60000)
    public void withoutOrderingStageTheLinkReorders() throws Exception {
        final Map<Integer, List<Integer>> delivered = runOverShufflingLink(false);
        assertEquals(100, delivered.get(1).size());
        assertNotEquals(sequence(100), delivered.get(1));
    }

    private Map<Integer, List<Integer>> runOverShufflingLink(final boolean withOrdering)
            throws Exception {
        final int perFlow = 100;
        final Map<Integer, List<Integer>> delivered = new ConcurrentHashMap<Integer, List<Integer>>();
        delivered.put(1, Collections.synchronizedList(new ArrayList<Integer>()));
        delivered.put(2, Collections.synchronizedList(new ArrayList<Integer>()));
        final CountDownLatch done = new CountDownLatch(2 * perFlow);
        final ExecutorService pool = Executors.newFixedThreadPool(4);
        final ShufflingLinkDriver driver = new ShufflingLinkDriver(10, 42L);

        final ChainBuilder builder = ChainBuilder.over(driver);
        if (withOrdering) {
            builder.stage(new OrderingStage());
        }
        final Chain chain = builder
                .stage(new HeaderCodecStage())
                .scheduler(pool)
                .deliveringTo(e -> {
                    delivered.get(e.header().getOperation().getValue()).add((Integer) e.body());
                    done.countDown();
                })
                .build();
        try {
            for (int i = 0; i < perFlow; i++) {
                chain.send(chain.outbound(header(1), Integer.valueOf(i)));
                chain.send(chain.outbound(header(2), Integer.valueOf(i)));
            }
            assertTrue("not all delivered", done.await(30, TimeUnit.SECONDS));
        } finally {
            chain.close();
            pool.shutdown();
            driver.close();
        }
        return delivered;
    }

    // ---------------------------------------------------- priority egress

    /**
     * The OPS-SAT case: a bulk LOW flow saturates a slow link; a CONTROL message
     * sent mid-flood is written within a few frames instead of queuing behind
     * the whole bounded backlog.
     */
    @Test(timeout = 60000)
    public void controlOvertakesBulkFlowOnSlowLink() throws Exception {
        final int capacity = 12;
        final RecordingLinkDriver link = new RecordingLinkDriver(3, false);
        final Chain chain = ChainBuilder.over(link)
                .stage(new IntCodecStage())
                .egressCapacity(capacity)
                .deliveringTo(e -> {
                })
                .build();
        final Thread bulk = new Thread(() -> {
            try {
                for (int i = 0; i < 60; i++) {
                    final Exchange x = chain.outbound(null, Integer.valueOf(i));
                    Priority.write(x.supplements(), Priority.LOW);
                    chain.send(x);
                }
            } catch (MALException ex) {
                throw new RuntimeException(ex);
            }
        });
        try {
            bulk.start();
            waitUntil(() -> link.sent.size() >= 5);
            final int start = link.sent.size();

            final Exchange control = chain.outbound(null, Integer.valueOf(999));
            Priority.write(control.supplements(), Priority.CONTROL);
            chain.send(control);
            waitUntil(() -> link.sent.contains(999));

            final int waitedFrames = link.sent.indexOf(999) - start;
            assertTrue("CONTROL waited " + waitedFrames + " frames; a FIFO would wait ~"
                    + capacity, waitedFrames <= 6);
            bulk.join(30000);
        } finally {
            chain.close();
        }
    }

    /**
     * With the egress full, a further send blocks on the sender's thread until a
     * frame is written.
     */
    @Test(timeout = 60000)
    public void sendBlocksWhileEgressIsFull() throws Exception {
        final RecordingLinkDriver link = new RecordingLinkDriver(0, true);
        final Chain chain = ChainBuilder.over(link)
                .stage(new IntCodecStage())
                .egressCapacity(2)
                .deliveringTo(e -> {
                })
                .build();
        try {
            chain.send(chain.outbound(null, Integer.valueOf(1)));
            chain.send(chain.outbound(null, Integer.valueOf(2)));

            final AtomicBoolean completed = new AtomicBoolean(false);
            final Thread third = new Thread(() -> {
                try {
                    chain.send(chain.outbound(null, Integer.valueOf(3)));
                    completed.set(true);
                } catch (MALException ex) {
                    throw new RuntimeException(ex);
                }
            });
            third.start();
            third.join(500);
            assertTrue("third send should be blocked", third.isAlive());

            link.release.countDown();
            third.join(10000);
            assertFalse("third send should have completed", third.isAlive());
            assertTrue(completed.get());
            waitUntil(() -> link.sent.size() == 3);
            assertEquals("[1, 2, 3]", link.sent.toString());
        } finally {
            chain.close();
        }
    }

    // -------------------------------------------------------- failure paths

    /**
     * A stateless stage that drops some messages and fails on others, upstream
     * of a CHANNEL_SERIAL stage, with a small egress: the gaps are skipped (no
     * stall), the slots are returned (no leak — a leak would block send), and
     * the survivors arrive in order.
     */
    @Test(timeout = 60000)
    public void dropsAndFailuresNeitherStallNorLeak() throws Exception {
        final int messages = 300;
        final List<Integer> expected = new ArrayList<Integer>();
        for (int i = 0; i < messages; i++) {
            if (DroppingStage.survives(i)) {
                expected.add(i);
            }
        }
        final RecordingSerialStage serial = new RecordingSerialStage();
        final List<Integer> delivered = new CopyOnWriteArrayList<Integer>();
        final CountDownLatch done = new CountDownLatch(expected.size());
        final ExecutorService pool = Executors.newFixedThreadPool(4);
        final LoopbackLinkDriver driver = new LoopbackLinkDriver();
        final Chain chain = ChainBuilder.over(driver)
                .stage(new DroppingStage())
                .stage(serial)
                .stage(new IntCodecStage())
                .scheduler(pool)
                .egressCapacity(4)
                .deliveringTo(e -> {
                    delivered.add((Integer) e.body());
                    done.countDown();
                })
                .build();
        try {
            for (int i = 0; i < messages; i++) {
                chain.send(chain.outbound(null, Integer.valueOf(i)));
            }
            assertTrue("chain stalled", done.await(30, TimeUnit.SECONDS));
        } finally {
            chain.close();
            pool.shutdown();
            driver.close();
        }
        assertEquals(expected, serial.downSeen);
        assertEquals(expected, delivered);
    }

    /**
     * A stateless stage that forwards a message twice is rejected on the second
     * forward: every message is delivered exactly once and nothing stalls.
     */
    @Test(timeout = 60000)
    public void statelessSplitIsRejected() throws Exception {
        final int messages = 20;
        final AtomicInteger deliveries = new AtomicInteger(0);
        final CountDownLatch done = new CountDownLatch(messages);
        final ExecutorService pool = Executors.newFixedThreadPool(2);
        final LoopbackLinkDriver driver = new LoopbackLinkDriver();
        final Chain chain = ChainBuilder.over(driver)
                .stage(new SplittingStage())
                .stage(new IntCodecStage())
                .scheduler(pool)
                .deliveringTo(e -> {
                    deliveries.incrementAndGet();
                    done.countDown();
                })
                .build();
        try {
            for (int i = 0; i < messages; i++) {
                chain.send(chain.outbound(null, Integer.valueOf(i)));
            }
            assertTrue("chain stalled", done.await(30, TimeUnit.SECONDS));
            Thread.sleep(200); // let any (illegal) duplicates surface
        } finally {
            chain.close();
            pool.shutdown();
            driver.close();
        }
        assertEquals(messages, deliveries.get());
    }

    /**
     * A consumer that sends a reply from inside its delivery callback, with a
     * tiny egress and a tiny worker pool, does not deadlock: delivery runs on the
     * channel's own delivery thread, never on a shared worker.
     */
    @Test(timeout = 60000)
    public void sendingFromTheDeliveryCallbackDoesNotDeadlock() throws Exception {
        final int requests = 200;
        final AtomicReference<Chain> self = new AtomicReference<Chain>();
        final CountDownLatch replies = new CountDownLatch(requests);
        final ExecutorService pool = Executors.newFixedThreadPool(2);
        final LoopbackLinkDriver driver = new LoopbackLinkDriver();
        final Chain chain = ChainBuilder.over(driver)
                .stage(new IntCodecStage())
                .scheduler(pool)
                .egressCapacity(2)
                .deliveringTo(e -> {
                    final int body = (Integer) e.body();
                    if (body < requests) {
                        // Reply re-entrantly; blocks whenever the egress is full.
                        self.get().send(self.get().outbound(null, Integer.valueOf(body + requests)));
                    } else {
                        replies.countDown();
                    }
                })
                .build();
        self.set(chain);
        try {
            for (int i = 0; i < requests; i++) {
                chain.send(chain.outbound(null, Integer.valueOf(i)));
            }
            assertTrue("deadlocked or lost replies", replies.await(30, TimeUnit.SECONDS));
        } finally {
            chain.close();
            pool.shutdown();
            driver.close();
        }
    }

    // ---------------------------------------------------------------- helpers

    private static List<Integer> sequence(final int n) {
        final List<Integer> list = new ArrayList<Integer>();
        for (int i = 0; i < n; i++) {
            list.add(i);
        }
        return list;
    }

    private interface Condition {

        boolean holds();
    }

    private static void waitUntil(final Condition condition) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + 20000;
        while (!condition.holds()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("condition not reached in time");
            }
            Thread.sleep(1);
        }
    }

    /**
     * STATELESS: drops every third message, fails on a few others, forwards the
     * rest.
     */
    private static final class DroppingStage extends PassThroughStage {

        static boolean survives(final int body) {
            return body % 3 != 0 && body % 50 != 1;
        }

        @Override
        public void outbound(final Exchange x, final Outbound next) throws MALException {
            final int body = (Integer) x.body();
            if (body % 50 == 1) {
                throw new MALException("injected failure for " + body);
            }
            if (body % 3 == 0) {
                return; // drop
            }
            next.forward(x);
        }
    }

    /**
     * STATELESS, illegally: forwards every message twice.
     */
    private static final class SplittingStage extends PassThroughStage {

        @Override
        public void outbound(final Exchange x, final Outbound next) throws MALException {
            next.forward(x);
            next.forward(x);
        }
    }

    /**
     * A STATELESS stage that passes everything through; subclasses override.
     */
    private abstract static class PassThroughStage implements Stage {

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
        public void inbound(final Exchange x, final Inbound next) throws MALException {
            next.deliver(x);
        }
    }
}

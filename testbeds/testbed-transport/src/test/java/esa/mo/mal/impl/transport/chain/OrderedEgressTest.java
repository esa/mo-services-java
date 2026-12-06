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
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/**
 * Concurrency tests for the sequence-gated ordered egress.
 */
public class OrderedEgressTest {

    private static final int MESSAGES = 5000;
    private static final int THREADS = 16;

    /**
     * Tickets released out of order (from many threads, in a shuffled order)
     * still run strictly in ticket order, exactly once each, and never two at a
     * time.
     */
    @Test
    public void gateRunsActionsInTicketOrder() throws Exception {
        final SequenceGate gate = new SequenceGate();
        final Queue<Long> executionOrder = new ConcurrentLinkedQueue<Long>();
        final AtomicInteger inFlight = new AtomicInteger(0);
        final AtomicInteger overlaps = new AtomicInteger(0);

        // Assign tickets in order on one thread, then shuffle the release order.
        final List<Long> tickets = new ArrayList<Long>(MESSAGES);
        for (int i = 0; i < MESSAGES; i++) {
            tickets.add(gate.ticket());
        }
        final List<Long> shuffled = new ArrayList<Long>(tickets);
        Collections.shuffle(shuffled);

        final ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(MESSAGES);
        for (final Long ticket : shuffled) {
            pool.submit(new Runnable() {
                @Override
                public void run() {
                    try {
                        start.await();
                        gate.release(ticket, new SequenceGate.GatedAction() {
                            @Override
                            public void run() {
                                if (inFlight.incrementAndGet() != 1) {
                                    overlaps.incrementAndGet();
                                }
                                executionOrder.add(ticket);
                                inFlight.decrementAndGet();
                            }
                        });
                    } catch (InterruptedException | MALException ex) {
                        throw new RuntimeException(ex);
                    } finally {
                        done.countDown();
                    }
                }
            });
        }
        start.countDown();
        assertTrue("timed out", done.await(30, TimeUnit.SECONDS));
        pool.shutdown();

        assertEquals("every action runs once", MESSAGES, executionOrder.size());
        assertEquals("actions never overlap", 0, overlaps.get());
        long expected = 0;
        for (final Long actual : executionOrder) {
            assertEquals("egress must be strictly in ticket order", expected, actual.longValue());
            expected++;
        }
    }

    /**
     * Many threads sending concurrently through a chain (blocking on its bounded
     * egress) deliver every message exactly once, with no loss or duplication.
     */
    @Test
    public void concurrentSendersLoseNoMessages() throws Exception {
        final Set<String> delivered = new CopyOnWriteArraySet<String>();
        final AtomicInteger deliveredCount = new AtomicInteger(0);
        final CountDownLatch arrived = new CountDownLatch(MESSAGES);
        final Chain chain = ChainBuilder.over(new LoopbackLinkDriver())
                .stage(new StringCodecStage())
                .deliveringTo(new Inbound() {
                    @Override
                    public void deliver(final Exchange exchange) {
                        delivered.add((String) exchange.body());
                        deliveredCount.incrementAndGet();
                        arrived.countDown();
                    }
                })
                .build();

        final ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(MESSAGES);
        for (int i = 0; i < MESSAGES; i++) {
            final String payload = "msg-" + i;
            pool.submit(new Runnable() {
                @Override
                public void run() {
                    try {
                        start.await();
                        chain.send(chain.outbound(null, payload));
                    } catch (InterruptedException | MALException ex) {
                        throw new RuntimeException(ex);
                    } finally {
                        done.countDown();
                    }
                }
            });
        }
        start.countDown();
        assertTrue("timed out sending", done.await(30, TimeUnit.SECONDS));
        assertTrue("timed out delivering", arrived.await(30, TimeUnit.SECONDS));
        pool.shutdown();
        chain.close();

        assertEquals("no message lost or duplicated", MESSAGES, deliveredCount.get());
        assertEquals("all distinct payloads delivered", MESSAGES, delivered.size());
    }
}

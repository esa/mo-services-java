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

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/**
 * Tests the multi-threaded downward scheduler and its treatment of a
 * CHANNEL_SERIAL stage.
 */
public class SchedulerTest {

    private static final int MESSAGES = 1000;
    private static final int THREADS = 8;

    /**
     * Under the pool, a CHANNEL_SERIAL stage is entered one message at a time,
     * in ingress-ticket order, even though a STATELESS stage above it scrambles
     * the order in which messages arrive across threads.
     */
    @Test
    public void channelSerialStageSeesMessagesInOrderAndAlone() throws Exception {
        final RecordingSerialStage serial = new RecordingSerialStage();
        final CountDownLatch delivered = new CountDownLatch(MESSAGES);
        final ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            final Chain chain = ChainBuilder.over(new LoopbackLinkDriver())
                    .stage(new ScramblingStage())  // STATELESS, scrambles arrival
                    .stage(serial)                 // CHANNEL_SERIAL, under test
                    .stage(new IntCodecStage())    // STATELESS, body <-> bytes
                    .scheduler(pool)
                    .deliveringTo(new Inbound() {
                        @Override
                        public void deliver(final Exchange exchange) {
                            delivered.countDown();
                        }
                    })
                    .build();

            // Single producer: tickets 0..N-1 are assigned in payload order.
            for (int i = 0; i < MESSAGES; i++) {
                chain.send(chain.outbound(null, Integer.valueOf(i)));
            }

            assertTrue("timed out waiting for delivery", delivered.await(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }

        assertEquals("serial stage must never be entered concurrently", 0, serial.downOverlaps.get());
        assertEquals("serial stage must see every message", MESSAGES, serial.downSeen.size());
        for (int i = 0; i < MESSAGES; i++) {
            assertEquals("serial stage must see messages in ingress-ticket order",
                    Integer.valueOf(i), serial.downSeen.get(i));
        }
    }

    /**
     * Sending through a scheduled chain without an explicit MALException from
     * any stage never raises from {@code send} (processing is asynchronous).
     */
    @Test
    public void sendIsAsynchronousUnderScheduler() throws Exception {
        final CountDownLatch delivered = new CountDownLatch(1);
        final ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            final Chain chain = ChainBuilder.over(new LoopbackLinkDriver())
                    .stage(new IntCodecStage())
                    .scheduler(pool)
                    .deliveringTo(new Inbound() {
                        @Override
                        public void deliver(final Exchange exchange) {
                            delivered.countDown();
                        }
                    })
                    .build();

            chain.send(chain.outbound(null, Integer.valueOf(42)));
            assertTrue(delivered.await(10, TimeUnit.SECONDS));
        } catch (MALException ex) {
            throw new AssertionError("send must not raise under the scheduler", ex);
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }
}

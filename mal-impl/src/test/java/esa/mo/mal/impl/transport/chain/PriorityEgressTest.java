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
import java.util.Collections;
import java.util.List;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.Priority;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/**
 * Tests the bounded, priority-ordered egress.
 */
public class PriorityEgressTest {

    private static ByteBuffer tag(final int n) {
        return ByteBuffer.wrap(new byte[]{(byte) n});
    }

    /**
     * Once several frames are queued, the writer drains them highest-priority
     * first, FIFO within a priority.
     */
    @Test
    public void drainsInPriorityThenFifoOrder() throws Exception {
        final GatedLink link = new GatedLink();
        final PriorityEgress egress = new PriorityEgress(link, 100);
        try {
            egress.enqueue(Priority.NORMAL, tag(1));        // primer: writer takes it and blocks
            assertTrue("writer did not start the primer send", link.inFirstSend.await(5, TimeUnit.SECONDS));

            // These pile up in the queue while the writer is blocked on the primer.
            egress.enqueue(Priority.LOW, tag(2));
            egress.enqueue(Priority.HIGH, tag(3));
            egress.enqueue(Priority.CONTROL, tag(4));
            egress.enqueue(Priority.LOW, tag(5));

            link.release.countDown();                       // unblock all sends
            waitForSize(link.sent, 5);
        } finally {
            egress.close();
        }
        // primer first (already being sent), then CONTROL, HIGH, then the two LOW in FIFO.
        assertEquals("[1, 4, 3, 2, 5]", link.sent.toString());
    }

    /**
     * When in-flight frames reach the capacity, a further enqueue blocks until a
     * send completes — back-pressure.
     */
    @Test
    public void enqueueBlocksWhenFull() throws Exception {
        final GatedLink link = new GatedLink();
        final PriorityEgress egress = new PriorityEgress(link, 2);  // capacity 2
        try {
            egress.enqueue(Priority.NORMAL, tag(1));  // writer takes it, blocks in send (slot held)
            assertTrue(link.inFirstSend.await(5, TimeUnit.SECONDS));
            egress.enqueue(Priority.NORMAL, tag(2));  // fills the second slot

            final AtomicBoolean completed = new AtomicBoolean(false);
            final Thread third = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        egress.enqueue(Priority.NORMAL, tag(3));
                        completed.set(true);
                    } catch (MALException ex) {
                        throw new RuntimeException(ex);
                    }
                }
            });
            third.start();
            third.join(1000);
            assertTrue("3rd enqueue should still be blocked", third.isAlive());
            assertFalse(completed.get());

            link.release.countDown();                  // a send completes, freeing a slot
            third.join(5000);
            assertFalse("3rd enqueue should have unblocked", third.isAlive());
            assertTrue(completed.get());
        } finally {
            egress.close();
        }
    }

    @Test
    public void prioritiesFallIntoFourClasses() {
        assertEquals(0, PriorityEgress.classOf(new UOctet((short) 0)));
        assertEquals(0, PriorityEgress.classOf(Priority.LOW));
        assertEquals(0, PriorityEgress.classOf(new UOctet((short) 127)));
        assertEquals(1, PriorityEgress.classOf(Priority.NORMAL));
        assertEquals(1, PriorityEgress.classOf(null));
        assertEquals(1, PriorityEgress.classOf(new UOctet((short) 191)));
        assertEquals(2, PriorityEgress.classOf(Priority.HIGH));
        assertEquals(2, PriorityEgress.classOf(new UOctet((short) 254)));
        assertEquals(3, PriorityEgress.classOf(Priority.CONTROL));
    }

    /**
     * A full NORMAL class blocks NORMAL senders only: CONTROL, HIGH and LOW are
     * admitted at once.
     */
    @Test(timeout = 20000)
    public void aFullClassBlocksOnlyItsOwnSenders() throws Exception {
        final GatedLink link = new GatedLink();
        final PriorityEgress egress = new PriorityEgress(link, 2);
        try {
            egress.enqueue(Priority.NORMAL, tag(1));
            assertTrue(link.inFirstSend.await(5, TimeUnit.SECONDS));
            egress.enqueue(Priority.NORMAL, tag(2));   // NORMAL class now full

            final Thread normal = blockedEnqueue(egress, Priority.NORMAL, 3);
            assertTrue("a NORMAL sender must wait for its full class", normal.isAlive());

            for (final UOctet other : new UOctet[]{Priority.CONTROL, Priority.HIGH, Priority.LOW}) {
                final long start = System.nanoTime();
                final int reserved = egress.reserve(other, 1000);
                assertTrue(other + " admission waited", System.nanoTime() - start < TimeUnit.MILLISECONDS.toNanos(200));
                egress.cancelReservation(reserved);
            }
            link.release.countDown();
            normal.join(5000);
            assertFalse("the NORMAL sender is admitted once its class has room", normal.isAlive());
        } finally {
            egress.close();
        }
    }

    /**
     * A class that has queued its byte limit admits no further sender until
     * bytes are written; other classes are unaffected. A frame larger than the
     * limit is still admitted when its class is empty.
     */
    @Test(timeout = 20000)
    public void theByteLimitIsAHighWaterMarkPerClass() throws Exception {
        final GatedLink link = new GatedLink();
        final PriorityEgress egress = new PriorityEgress(link, 32, 100);
        try {
            egress.enqueue(Priority.NORMAL, sized(1, 10));
            assertTrue(link.inFirstSend.await(5, TimeUnit.SECONDS));
            egress.enqueue(Priority.NORMAL, sized(2, 150));  // above the limit, admitted: was below
            assertEquals(160, egress.queuedBytes(PriorityEgress.classOf(Priority.NORMAL)));

            final Thread normal = blockedEnqueue(egress, Priority.NORMAL, 3);
            assertTrue("NORMAL is over its byte limit", normal.isAlive());
            egress.cancelReservation(egress.reserve(Priority.HIGH, 1000));

            link.release.countDown();
            normal.join(5000);
            assertFalse(normal.isAlive());
            waitForSize(link.sent, 3);
            assertEquals(0, egress.queuedBytes(PriorityEgress.classOf(Priority.NORMAL)));
        } finally {
            egress.close();
        }
    }

    @Test(timeout = 20000)
    public void aFullClassTimesOutAndReturnsNothing() throws Exception {
        final GatedLink link = new GatedLink();
        final PriorityEgress egress = new PriorityEgress(link, 1, 50);
        try {
            egress.enqueue(Priority.HIGH, sized(1, 100));
            assertTrue(link.inFirstSend.await(5, TimeUnit.SECONDS));
            try {
                egress.reserve(Priority.HIGH, 200);
                throw new AssertionError("the HIGH class is full");
            } catch (MALException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("HIGH"));
            }
            link.release.countDown();
            waitForSize(link.sent, 1);
            // The failed reservation returned nothing extra: exactly one slot is free.
            final int reserved = egress.reserve(Priority.HIGH, 1000);
            try {
                egress.reserve(Priority.HIGH, 100);
                throw new AssertionError("only one HIGH slot exists");
            } catch (MALException expected) {
                // As expected.
            }
            egress.cancelReservation(reserved);
        } finally {
            egress.close();
        }
    }

    /**
     * A message keeps counting against the class it reserved even if its
     * priority changed before it was queued, so every slot is returned to the
     * class it came from.
     */
    @Test(timeout = 20000)
    public void slotsReturnToTheReservedClass() throws Exception {
        final GatedLink link = new GatedLink();
        link.release.countDown();
        final PriorityEgress egress = new PriorityEgress(link, 1);
        try {
            for (int i = 0; i < 5; i++) {
                final int reserved = egress.reserve(Priority.LOW, 1000);
                egress.submit(reserved, Priority.CONTROL, tag(i), null);
                waitForSize(link.sent, i + 1);
            }
            egress.cancelReservation(egress.reserve(Priority.CONTROL, 1000));
            egress.cancelReservation(egress.reserve(Priority.LOW, 1000));
        } finally {
            egress.close();
        }
    }

    @Test(timeout = 20000)
    public void closingWakesSendersWaitingForBytes() throws Exception {
        final GatedLink link = new GatedLink();
        final PriorityEgress egress = new PriorityEgress(link, 32, 10);
        egress.enqueue(Priority.NORMAL, sized(1, 20));
        assertTrue(link.inFirstSend.await(5, TimeUnit.SECONDS));
        final AtomicBoolean failed = new AtomicBoolean(false);
        final Thread waiting = new Thread(() -> {
            try {
                egress.reserve(Priority.NORMAL, -1);
            } catch (MALException expected) {
                failed.set(true);
            }
        });
        waiting.start();
        waiting.join(300);
        assertTrue(waiting.isAlive());
        // Close while the write is still blocked, so no bytes free up: only
        // the close can release the waiting sender.
        final Thread closer = new Thread(egress::close);
        closer.start();
        waiting.join(5000);
        assertFalse(waiting.isAlive());
        assertTrue("the waiting sender fails when the egress closes", failed.get());
        link.release.countDown();
        closer.join(10000);
    }

    private static ByteBuffer sized(final int tag, final int size) {
        final byte[] bytes = new byte[size];
        bytes[0] = (byte) tag;
        return ByteBuffer.wrap(bytes);
    }

    private static Thread blockedEnqueue(final PriorityEgress egress, final UOctet priority,
            final int tag) throws InterruptedException {
        final Thread thread = new Thread(() -> {
            try {
                egress.enqueue(priority, tag(tag));
            } catch (MALException ex) {
                throw new RuntimeException(ex);
            }
        });
        thread.start();
        thread.join(500);
        return thread;
    }

    private static void waitForSize(final List<Integer> list, final int size) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + 5000;
        while (list.size() < size && System.currentTimeMillis() < deadline) {
            Thread.sleep(5);
        }
        assertEquals(size, list.size());
    }

    /**
     * A link whose every send blocks until {@link #release} is counted down, and
     * that records the tag byte of each frame it sends.
     */
    private static final class GatedLink implements Link {

        final List<Integer> sent = Collections.synchronizedList(new ArrayList<Integer>());
        final CountDownLatch inFirstSend = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        private final AtomicBoolean first = new AtomicBoolean(true);

        @Override
        public void send(final ByteBuffer frame) throws MALException {
            if (first.compareAndSet(true, false)) {
                inFirstSend.countDown();
            }
            try {
                release.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new MALException("interrupted", ex);
            }
            sent.add((int) frame.get(0));
        }

        @Override
        public URI remote() {
            return new URI("test://peer");
        }

        @Override
        public void close() {
        }
    }
}

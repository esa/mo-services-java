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

import esa.mo.testbed.transport.adapter.LoopbackAdapter;
import esa.mo.testbed.transport.adapter.TransportNode;
import esa.mo.testbed.transport.emulation.EmulatedAdapter;
import esa.mo.testbed.transport.emulation.LinkConditions;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * The emulator imposes what its conditions say, and declares the capabilities
 * that remain true. Measured over the in-memory loopback, whose own cost is
 * negligible at these scales.
 */
public class EmulatedAdapterTest {

    private EmulatedAdapter adapter;
    private TransportNode nodeA;
    private TransportNode nodeB;
    private RecordingSink sinkB;
    private RecordingSink sinkA;

    private Link open(final LinkConditions conditions) throws Exception {
        adapter = new EmulatedAdapter(new LoopbackAdapter(), conditions);
        sinkA = new RecordingSink(adapter);
        sinkB = new RecordingSink(adapter);
        nodeA = adapter.openNode(sinkA);
        nodeB = adapter.openNode(sinkB);
        return nodeA.driver().connect(nodeB.address(), Collections.<String, Object>emptyMap());
    }

    @After
    public void close() {
        if (nodeA != null) {
            nodeA.close();
        }
        if (nodeB != null) {
            nodeB.close();
        }
    }

    private void send(final Link link, final byte[] bytes) throws MALException {
        link.send(adapter.frame(ByteBuffer.wrap(bytes)));
    }

    @Test(timeout = 30000)
    public void bandwidthLimitsTheLineRate() throws Exception {
        // 1 Mbit/s: 10 frames of 12,500 bytes are 1 s of transmission.
        final Link link = open(LinkConditions.builder().bandwidth(1_000_000).build());
        final long start = System.nanoTime();
        for (int i = 0; i < 10; i++) {
            send(link, TestBytes.tagged(1, i, 12_500));
        }
        for (int i = 0; i < 10; i++) {
            assertNotNull(sinkB.next(10, TimeUnit.SECONDS));
        }
        final double seconds = (System.nanoTime() - start) / 1e9;
        assertTrue("took " + seconds + " s for 1 s of transmission", seconds > 0.95 && seconds < 1.4);
    }

    @Test(timeout = 30000)
    public void delayIsAddedToEveryFrame() throws Exception {
        final Link link = open(LinkConditions.builder().delay(50, TimeUnit.MILLISECONDS).build());
        for (int i = 0; i < 20; i++) {
            final long sent = System.nanoTime();
            send(link, TestBytes.tagged(1, i, 100));
            final RecordingSink.Received received = sinkB.next(5, TimeUnit.SECONDS);
            assertNotNull(received);
            final double millis = (received.atNanos - sent) / 1e6;
            assertTrue("frame took " + millis + " ms with a 50 ms delay", millis >= 49 && millis < 120);
        }
    }

    @Test(timeout = 30000)
    public void jitterNeverReorders() throws Exception {
        final Link link = open(LinkConditions.builder().delay(2, TimeUnit.MILLISECONDS)
                .jitter(5, TimeUnit.MILLISECONDS).build());
        assertTrue(nodeA.driver().capabilities().has(Capability.ORDERED));
        for (int i = 0; i < 500; i++) {
            send(link, TestBytes.tagged(1, i, 32));
        }
        for (int i = 0; i < 500; i++) {
            assertEquals(i, TestBytes.sequence(sinkB.next(5, TimeUnit.SECONDS).bytes));
        }
    }

    @Test(timeout = 60000)
    public void lossDropsTheConfiguredShareAndRemovesReliable() throws Exception {
        final Link link = open(LinkConditions.builder().loss(0.3).seed(7).build());
        assertFalse(nodeA.driver().capabilities().has(Capability.RELIABLE));
        assertTrue("loss alone keeps ORDERED", nodeA.driver().capabilities().has(Capability.ORDERED));
        final int sent = 4000;
        for (int i = 0; i < sent; i++) {
            send(link, TestBytes.tagged(1, i, 16));
        }
        int received = 0;
        while (sinkB.next(500, TimeUnit.MILLISECONDS) != null) {
            received++;
        }
        final double lost = 1.0 - (double) received / sent;
        assertTrue("lost " + lost, lost > 0.26 && lost < 0.34);
        assertEquals((double) (sent - received), adapter.metrics().get("emulator.framesDropped"), 0.0);
    }

    @Test(timeout = 60000)
    public void duplicatesDeliverTwiceAndRemoveOrdered() throws Exception {
        final Link link = open(LinkConditions.builder().duplicates(0.2).seed(3).build());
        assertFalse(nodeA.driver().capabilities().has(Capability.ORDERED));
        final int sent = 2000;
        for (int i = 0; i < sent; i++) {
            send(link, TestBytes.tagged(1, i, 16));
        }
        int received = 0;
        while (sinkB.next(500, TimeUnit.MILLISECONDS) != null) {
            received++;
        }
        final double extra = (double) received / sent - 1.0;
        assertTrue("duplicated " + extra, extra > 0.16 && extra < 0.24);
    }

    @Test(timeout = 60000)
    public void reorderingLetsLaterFramesOvertake() throws Exception {
        final Link link = open(LinkConditions.builder().delay(1, TimeUnit.MILLISECONDS)
                .reorder(0.1, 20, TimeUnit.MILLISECONDS).seed(11).build());
        assertFalse(nodeA.driver().capabilities().has(Capability.ORDERED));
        final int sent = 500;
        for (int i = 0; i < sent; i++) {
            send(link, TestBytes.tagged(1, i, 16));
        }
        int inversions = 0;
        int previous = -1;
        for (int i = 0; i < sent; i++) {
            final int sequence = TestBytes.sequence(sinkB.next(5, TimeUnit.SECONDS).bytes);
            if (sequence < previous) {
                inversions++;
            }
            previous = sequence;
        }
        assertTrue("no frame was overtaken", inversions > 0);
        assertNull("no frame may be lost or duplicated", sinkB.next(200, TimeUnit.MILLISECONDS));
    }

    @Test(timeout = 30000)
    public void closureArrivesAfterDelayedFrames() throws Exception {
        final Link link = open(LinkConditions.builder().delay(100, TimeUnit.MILLISECONDS).build());
        for (int i = 0; i < 5; i++) {
            send(link, TestBytes.tagged(1, i, 64));
        }
        link.close();
        Link inbound = null;
        long lastFrame = -1;
        for (int i = 0; i < 5; i++) {
            final RecordingSink.Received received = sinkB.next(5, TimeUnit.SECONDS);
            assertNotNull("frame " + i, received);
            inbound = received.link;
            lastFrame = received.order;
        }
        assertSame(inbound, sinkB.nextClosed(5, TimeUnit.SECONDS));
        assertTrue("the closure overtook a delayed frame", sinkB.closureOrder(inbound) > lastFrame);
    }

    @Test(timeout = 30000)
    public void disconnectCutsEveryLink() throws Exception {
        final Link link = open(LinkConditions.builder().delay(1, TimeUnit.MILLISECONDS).build());
        send(link, TestBytes.tagged(1, 0, 64));
        final Link inbound = sinkB.next(5, TimeUnit.SECONDS).link;
        adapter.disconnectAll();
        assertSame(inbound, sinkB.nextClosed(5, TimeUnit.SECONDS));
        assertSame(link, sinkA.nextClosed(5, TimeUnit.SECONDS));
    }
}

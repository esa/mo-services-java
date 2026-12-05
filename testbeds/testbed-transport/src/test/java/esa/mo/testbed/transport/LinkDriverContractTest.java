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

import esa.mo.testbed.transport.adapter.Adapters;
import esa.mo.testbed.transport.adapter.TransportAdapter;
import esa.mo.testbed.transport.adapter.TransportNode;
import esa.mo.testbed.transport.emulation.EmulatedAdapter;
import esa.mo.testbed.transport.emulation.LinkConditions;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * The contract every {@code LinkDriver} must honour, run against each adapter.
 * Tests of a capability run only for drivers that declare it, and then check
 * that the declaration is true, since the chain omits stages on its strength.
 *
 * <p>
 * The adapters are the built-in ones, plus TCP and loopback behind a lossless
 * emulated link (delay and jitter), which must keep every guarantee. Another
 * adapter is added with {@code -Dtestbed.transport.contract.adapters=a,b,...}
 * (built-in names or adapter class names).
 */
@RunWith(Parameterized.class)
public class LinkDriverContractTest {

    private static final long WAIT_SECONDS = 20;

    private final TransportAdapter adapter;
    private RecordingSink sinkA;
    private RecordingSink sinkB;
    private TransportNode nodeA;
    private TransportNode nodeB;

    public LinkDriverContractTest(final String name, final TransportAdapter adapter) {
        this.adapter = adapter;
    }

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> adapters() {
        final List<TransportAdapter> list = new ArrayList<TransportAdapter>();
        final String configured = System.getProperty("testbed.transport.contract.adapters");
        if (configured != null && !configured.trim().isEmpty()) {
            list.addAll(Adapters.list(configured));
        } else {
            list.addAll(Adapters.list("loopback,tcp,rmi,zmtp"));
            final LinkConditions lossless = LinkConditions.builder()
                    .delay(2, TimeUnit.MILLISECONDS).jitter(1, TimeUnit.MILLISECONDS)
                    .bandwidth(500_000_000L).build();
            list.add(new EmulatedAdapter(Adapters.byName("tcp"), lossless));
            list.add(new EmulatedAdapter(Adapters.byName("loopback"), lossless));
        }
        final List<Object[]> parameters = new ArrayList<Object[]>();
        for (final TransportAdapter a : list) {
            parameters.add(new Object[]{a.name(), a});
        }
        return parameters;
    }

    @Before
    public void openNodes() throws Exception {
        sinkA = new RecordingSink(adapter);
        sinkB = new RecordingSink(adapter);
        nodeA = adapter.openNode(sinkA);
        nodeB = adapter.openNode(sinkB);
    }

    @After
    public void closeNodesAndCheckClosures() throws Exception {
        if (nodeA != null) {
            nodeA.close();
        }
        if (nodeB != null) {
            nodeB.close();
        }
        // Closures triggered by closing the nodes arrive asynchronously.
        Thread.sleep(200);
        assertTrue("a link was reported closed more than once on node A",
                sinkA.maxClosuresPerLink() <= 1);
        assertTrue("a link was reported closed more than once on node B",
                sinkB.maxClosuresPerLink() <= 1);
    }

    private CapabilitySet capabilities() {
        return nodeA.driver().capabilities();
    }

    private Link connect() throws MALException {
        return nodeA.driver().connect(nodeB.address(), Collections.<String, Object>emptyMap());
    }

    private void send(final Link link, final byte[] bytes) throws MALException {
        link.send(adapter.frame(ByteBuffer.wrap(bytes)));
    }

    private RecordingSink.Received expectFrame(final RecordingSink sink) throws InterruptedException {
        final RecordingSink.Received received = sink.next(WAIT_SECONDS, TimeUnit.SECONDS);
        assertNotNull("no frame arrived within " + WAIT_SECONDS + " s", received);
        return received;
    }

    // ------------------------------------------------------------- identity

    @Test(timeout = 60000)
    public void declaresProtocolAndCapabilities() {
        assertNotNull("protocol", nodeA.driver().protocol());
        assertTrue("protocol is empty", !nodeA.driver().protocol().trim().isEmpty());
        assertNotNull("capabilities", capabilities());
        assertNotNull("address", nodeA.address());
    }

    // ------------------------------------------------------------ delivery

    @Test(timeout = 60000)
    public void deliversFramesIntact() throws Exception {
        final Link link = connect();
        final int[] sizes = {0, 1, 7, 1000, 65536, 1 << 20};
        for (int i = 0; i < sizes.length; i++) {
            final byte[] sent = TestBytes.pattern(sizes[i], i);
            send(link, sent);
            final RecordingSink.Received received = expectFrame(sinkB);
            assertArrayEquals("frame of " + sizes[i] + " bytes", sent, received.bytes);
        }
    }

    @Test(timeout = 120000)
    public void deliversALargeFrame() throws Exception {
        final int size = Integer.getInteger("testbed.transport.largeFrameBytes", 32 << 20);
        final Link link = connect();
        final byte[] sent = TestBytes.pattern(size, 99);
        send(link, sent);
        final RecordingSink.Received received = expectFrame(sinkB);
        assertEquals("length", sent.length, received.bytes.length);
        assertTrue("content", Arrays.equals(sent, received.bytes));
    }

    @Test(timeout = 60000)
    public void framedPreservesMessageBoundaries() throws Exception {
        Assume.assumeTrue("driver does not declare FRAMED", capabilities().has(Capability.FRAMED));
        final Link link = connect();
        final int[] sizes = {10, 100_000, 3, 5000, 0, 1, 70_000, 2};
        for (int i = 0; i < sizes.length; i++) {
            send(link, TestBytes.pattern(sizes[i], 1000 + i));
        }
        final List<Integer> received = new ArrayList<Integer>();
        for (int i = 0; i < sizes.length; i++) {
            received.add(expectFrame(sinkB).bytes.length);
        }
        final List<Integer> expected = new ArrayList<Integer>();
        for (final int size : sizes) {
            expected.add(size);
        }
        if (!capabilities().has(Capability.ORDERED)) {
            Collections.sort(expected);
            Collections.sort(received);
        }
        assertEquals("frame sizes", expected, received);
    }

    @Test(timeout = 60000)
    public void orderedPreservesOrder() throws Exception {
        Assume.assumeTrue("driver does not declare ORDERED", capabilities().has(Capability.ORDERED));
        final Link link = connect();
        final int count = 2000;
        for (int i = 0; i < count; i++) {
            send(link, TestBytes.tagged(1, i, 16));
        }
        for (int i = 0; i < count; i++) {
            final byte[] bytes = expectFrame(sinkB).bytes;
            assertEquals("frame " + i + " arrived out of order", i, TestBytes.sequence(bytes));
        }
    }

    /**
     * Several threads share one link. Every frame must arrive whole (no frame
     * interleaved with another); a reliable driver delivers each exactly once,
     * an ordered one keeps each sender's order.
     */
    @Test(timeout = 120000)
    public void concurrentSendersShareALink() throws Exception {
        final Link link = connect();
        final int threads = 8;
        final int perThread = 300;
        final CountDownLatch start = new CountDownLatch(1);
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        final List<Thread> senders = new ArrayList<Thread>();
        for (int t = 0; t < threads; t++) {
            final int sender = t;
            final Thread thread = new Thread(() -> {
                try {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        send(link, TestBytes.tagged(sender, i, 64 + (i * 37) % 2048));
                    }
                } catch (Throwable ex) {
                    failure.compareAndSet(null, ex);
                }
            });
            thread.start();
            senders.add(thread);
        }
        start.countDown();
        for (final Thread thread : senders) {
            thread.join();
        }
        if (failure.get() != null) {
            throw new AssertionError("a sender failed", failure.get());
        }
        final boolean reliable = capabilities().has(Capability.RELIABLE);
        final boolean ordered = capabilities().has(Capability.ORDERED);
        final Map<Integer, Integer> lastSeen = new HashMap<Integer, Integer>();
        final Set<Long> seen = new HashSet<Long>();
        final int expected = threads * perThread;
        int received = 0;
        while (received < expected) {
            final RecordingSink.Received frame = reliable ? expectFrame(sinkB)
                    : sinkB.next(2, TimeUnit.SECONDS);
            if (frame == null) {
                break;
            }
            received++;
            assertTrue("frame corrupted or interleaved", TestBytes.intact(frame.bytes));
            final int sender = TestBytes.sender(frame.bytes);
            final int sequence = TestBytes.sequence(frame.bytes);
            assertTrue("frame delivered twice: " + sender + "/" + sequence,
                    seen.add(((long) sender << 32) | sequence) || !reliable);
            if (ordered) {
                final Integer previous = lastSeen.put(sender, sequence);
                assertTrue("sender " + sender + " frames reordered",
                        previous == null || previous < sequence);
            }
        }
        if (reliable) {
            assertEquals("frames delivered", expected, received);
        }
    }

    @Test(timeout = 60000)
    public void duplexCarriesRepliesOnTheSameLink() throws Exception {
        Assume.assumeTrue("driver does not declare DUPLEX", capabilities().has(Capability.DUPLEX));
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        sinkB.onEachFrame((inbound, bytes) -> {
            try {
                inbound.send(adapter.frame(ByteBuffer.wrap(TestBytes.tagged(2,
                        TestBytes.sequence(bytes), 100))));
            } catch (MALException | RuntimeException ex) {
                failure.compareAndSet(null, ex);
            }
        });
        final Link link = connect();
        send(link, TestBytes.tagged(1, 7, 100));
        final RecordingSink.Received reply = expectFrame(sinkA);
        if (failure.get() != null) {
            throw new AssertionError("the reply could not be sent", failure.get());
        }
        assertSame("the reply arrived on another link", link, reply.link);
        assertEquals(2, TestBytes.sender(reply.bytes));
        assertEquals(7, TestBytes.sequence(reply.bytes));
        assertTrue(TestBytes.intact(reply.bytes));
    }

    // ------------------------------------------------------------ closing

    @Test(timeout = 60000)
    public void closeIsIdempotent() throws Exception {
        final Link link = connect();
        send(link, TestBytes.tagged(1, 0, 32));
        expectFrame(sinkB);
        link.close();
        link.close();
        nodeA.close();
        nodeA.close();
    }

    @Test(timeout = 60000)
    public void sendOnAClosedLinkFails() throws Exception {
        final Link link = connect();
        link.close();
        try {
            send(link, TestBytes.tagged(1, 0, 32));
            fail("a send on a closed link must fail");
        } catch (MALException expected) {
            // The contract: a failed send raises MALException.
        }
    }

    @Test(timeout = 60000)
    public void connectingToAnUnreachableAddressFails() throws Exception {
        Assume.assumeTrue("the transport connects lazily", adapter.unreachableAddress() != null);
        try {
            nodeA.driver().connect(adapter.unreachableAddress(), Collections.<String, Object>emptyMap());
            fail("connecting to " + adapter.unreachableAddress() + " must fail");
        } catch (MALException expected) {
            // The contract: a failed connect raises MALException.
        }
    }

    @Test(timeout = 60000)
    public void peerCloseIsReportedOnce() throws Exception {
        Assume.assumeTrue("driver does not report a peer's close", adapter.reportsPeerClose());
        final Link link = connect();
        send(link, TestBytes.tagged(1, 0, 32));
        final Link inbound = expectFrame(sinkB).link;
        link.close();
        final Link closed = sinkB.nextClosed(WAIT_SECONDS, TimeUnit.SECONDS);
        assertNotNull("the peer's close was not reported", closed);
        assertSame("another link was reported closed", inbound, closed);
        Thread.sleep(300);
        assertEquals("closure reports", 1, sinkB.closures(inbound));
    }

    /**
     * The meaning of RELIABLE: the peer receives a message, or the sender is
     * told. A driver without it (one that queues for an absent peer) is not
     * held to this.
     */
    @Test(timeout = 60000)
    public void sendingToAClosedPeerEventuallyFails() throws Exception {
        Assume.assumeTrue("driver does not declare RELIABLE", capabilities().has(Capability.RELIABLE));
        final Link link = connect();
        send(link, TestBytes.tagged(1, 0, 32));
        expectFrame(sinkB);
        nodeB.close();
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        int sequence = 1;
        while (System.nanoTime() < deadline) {
            try {
                send(link, TestBytes.tagged(1, sequence++, 32));
            } catch (MALException expected) {
                return;
            }
            Thread.sleep(20);
        }
        fail("sends to a closed peer kept succeeding for " + WAIT_SECONDS + " s");
    }
}

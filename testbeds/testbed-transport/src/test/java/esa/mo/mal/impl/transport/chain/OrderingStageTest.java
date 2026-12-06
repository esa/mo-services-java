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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.NamedValue;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.structures.Union;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;
import org.ccsds.moims.mo.mal.transport.chain.Outbound;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import org.junit.Test;

/**
 * Tests the ordering stage: per-flow sequence stamping on the way down and
 * per-flow reordering on the way up.
 */
public class OrderingStageTest {

    private static MALMessageHeader header(final String from, final String to,
            final int area, final int service, final int operation) {
        return new MALMessageHeader(new Identifier(from), null, new Identifier(to), null, null,
                null, null, new UShort(area), new UShort(service), new UShort(operation), null,
                null, new NamedValueList());
    }

    private static Exchange exchange(final MALMessageHeader h, final Object body) {
        return new ExchangeImpl(h, CapabilitySet.EMPTY, null, null, body, null);
    }

    private static int seqOf(final Exchange e) {
        return OrderSeq.read(e.supplements()).getValue();
    }

    /**
     * Each flow gets its own 0,1,2,... sequence on the way down, independent of
     * other flows interleaved with it.
     */
    @Test
    public void downStampsPerFlowSequence() throws MALException {
        final OrderingStage stage = new OrderingStage();
        final Outbound sink = new Outbound() {
            @Override
            public void forward(final Exchange e) {
            }
        };
        final Exchange a0 = exchange(header("a", "b", 4, 1, 1), "a0");
        final Exchange b0 = exchange(header("a", "b", 4, 1, 2), "b0"); // different operation = different flow
        final Exchange a1 = exchange(header("a", "b", 4, 1, 1), "a1");
        final Exchange a2 = exchange(header("a", "b", 4, 1, 1), "a2");
        final Exchange b1 = exchange(header("a", "b", 4, 1, 2), "b1");

        stage.outbound(a0, sink);
        stage.outbound(b0, sink);
        stage.outbound(a1, sink);
        stage.outbound(a2, sink);
        stage.outbound(b1, sink);

        assertEquals(0, seqOf(a0));
        assertEquals(1, seqOf(a1));
        assertEquals(2, seqOf(a2));
        assertEquals(0, seqOf(b0));
        assertEquals(1, seqOf(b1));
    }

    /**
     * On the way up, messages arriving out of order are delivered in sequence
     * order; a gap holds its successors until it is filled.
     */
    @Test
    public void upReordersBySequence() throws MALException {
        final OrderingStage stage = new OrderingStage();
        final List<Object> delivered = new ArrayList<Object>();
        final Inbound sink = new Inbound() {
            @Override
            public void deliver(final Exchange e) {
                delivered.add(e.body());
            }
        };

        stage.inbound(received("a", "b", 4, 1, 1, 2, "m2"), sink); // out of order
        assertEquals("[]", delivered.toString());             // held behind 0,1
        stage.inbound(received("a", "b", 4, 1, 1, 0, "m0"), sink);
        assertEquals("[m0]", delivered.toString());           // 0 released, 2 still held
        stage.inbound(received("a", "b", 4, 1, 1, 1, "m1"), sink);
        assertEquals("[m0, m1, m2]", delivered.toString());   // 1 unblocks 1 and buffered 2
    }

    /**
     * Two flows are reordered independently; a gap in one does not hold up the
     * other.
     */
    @Test
    public void upReordersFlowsIndependently() throws MALException {
        final OrderingStage stage = new OrderingStage();
        final List<Object> delivered = new ArrayList<Object>();
        final Inbound sink = new Inbound() {
            @Override
            public void deliver(final Exchange e) {
                delivered.add(e.body());
            }
        };

        stage.inbound(received("a", "b", 4, 1, 1, 1, "A1"), sink);  // flow A gap at 0
        stage.inbound(received("a", "b", 4, 1, 2, 0, "B0"), sink);  // flow B delivers
        stage.inbound(received("a", "b", 4, 1, 2, 1, "B1"), sink);  // flow B delivers
        assertEquals("[B0, B1]", delivered.toString());        // A still blocked
        stage.inbound(received("a", "b", 4, 1, 1, 0, "A0"), sink);  // fills A's gap
        assertEquals("[B0, B1, A0, A1]", delivered.toString());
    }

    /**
     * The sequence is the chain's own: a delivered message no longer carries
     * it, and its other supplements are untouched.
     */
    @Test
    public void deliveredMessagesDoNotCarryTheSequence() throws MALException {
        final OrderingStage stage = new OrderingStage();
        final List<Exchange> delivered = new ArrayList<Exchange>();
        final Exchange e = received("a", "b", 4, 1, 1, 0, "m0");
        e.supplements().add(0, new NamedValue(new Identifier("kept"), new Union("k")));
        stage.inbound(e, delivered::add);
        assertEquals(1, delivered.size());
        assertNull(OrderSeq.read(delivered.get(0).supplements()));
        assertEquals(1, delivered.get(0).supplements().size());
        assertEquals(new Identifier("kept"), delivered.get(0).supplements().get(0).getName());
    }

    /**
     * A message with no orderSeq (ordering not enabled) passes straight through.
     */
    @Test
    public void unorderedMessagesPassThrough() throws MALException {
        final OrderingStage stage = new OrderingStage();
        final List<Object> delivered = new ArrayList<Object>();
        final Inbound sink = new Inbound() {
            @Override
            public void deliver(final Exchange e) {
                delivered.add(e.body());
            }
        };
        stage.inbound(exchange(header("a", "b", 4, 1, 1), "x"), sink);
        assertEquals("[x]", delivered.toString());
    }

    private static final long GAP_TIMEOUT_MILLIS = 100;

    private static Inbound collector(final List<Object> into) {
        return e -> into.add(e.body());
    }

    private static void awaitDelivered(final List<Object> delivered, final String expected)
            throws InterruptedException {
        final long deadline = System.currentTimeMillis() + 5000;
        while (!expected.equals(delivered.toString()) && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(expected, delivered.toString());
    }

    /**
     * A sender that restarts begins its sequence again at 0: the receiver,
     * expecting the next number, resumes from the lowest held message once
     * the gap timeout passes, and the flow continues in order.
     */
    @Test(timeout = 10000)
    public void aSenderRestartResumesAfterTheGapTimeout() throws Exception {
        final OrderingStage stage = new OrderingStage(GAP_TIMEOUT_MILLIS);
        final List<Object> delivered = new CopyOnWriteArrayList<Object>();
        final Inbound sink = collector(delivered);
        for (int i = 0; i < 3; i++) {
            stage.inbound(received("a", "b", 4, 1, 1, i, "m" + i), sink);
        }
        stage.inbound(received("a", "b", 4, 1, 1, 0, "r0"), sink);  // restarted sender
        stage.inbound(received("a", "b", 4, 1, 1, 1, "r1"), sink);
        assertEquals("[m0, m1, m2]", delivered.toString());     // held: 3 expected
        awaitDelivered(delivered, "[m0, m1, m2, r0, r1]");       // released by the timer
        stage.inbound(received("a", "b", 4, 1, 1, 2, "r2"), sink);
        assertEquals("[m0, m1, m2, r0, r1, r2]", delivered.toString());
    }

    /**
     * A receiver that starts while the sender is mid-sequence resumes from the
     * first message it holds once the gap timeout passes.
     */
    @Test(timeout = 10000)
    public void aReceiverJoiningMidSequenceResumesAfterTheGapTimeout() throws Exception {
        final OrderingStage stage = new OrderingStage(GAP_TIMEOUT_MILLIS);
        final List<Object> delivered = new CopyOnWriteArrayList<Object>();
        final Inbound sink = collector(delivered);
        stage.inbound(received("a", "b", 4, 1, 1, 58, "m58"), sink);
        stage.inbound(received("a", "b", 4, 1, 1, 57, "m57"), sink);
        assertEquals("[]", delivered.toString());
        awaitDelivered(delivered, "[m57, m58]");
        stage.inbound(received("a", "b", 4, 1, 1, 59, "m59"), sink);
        assertEquals("[m57, m58, m59]", delivered.toString());
    }

    /**
     * After a lost message the flow resumes after the timeout, in order, and a
     * second gap is timed from when the first one closed.
     */
    @Test(timeout = 10000)
    public void aLostMessageIsSkippedAfterTheGapTimeout() throws Exception {
        final OrderingStage stage = new OrderingStage(GAP_TIMEOUT_MILLIS);
        final List<Object> delivered = new CopyOnWriteArrayList<Object>();
        final Inbound sink = collector(delivered);
        stage.inbound(received("a", "b", 4, 1, 1, 0, "m0"), sink);
        stage.inbound(received("a", "b", 4, 1, 1, 3, "m3"), sink);   // 1 lost
        stage.inbound(received("a", "b", 4, 1, 1, 2, "m2"), sink);
        stage.inbound(received("a", "b", 4, 1, 1, 5, "m5"), sink);   // 4 lost
        awaitDelivered(delivered, "[m0, m2, m3, m5]");
    }

    /**
     * Without a timeout a gap holds its successors indefinitely.
     */
    @Test(timeout = 10000)
    public void withoutATimeoutAGapHolds() throws Exception {
        final OrderingStage stage = new OrderingStage();
        final List<Object> delivered = new CopyOnWriteArrayList<Object>();
        stage.inbound(received("a", "b", 4, 1, 1, 1, "m1"), collector(delivered));
        Thread.sleep(3 * GAP_TIMEOUT_MILLIS);
        assertEquals("[]", delivered.toString());
    }

    /**
     * A new flow beyond the limit replaces the least recently active one,
     * whose held messages are released in sequence order first.
     */
    @Test
    public void aNewFlowBeyondTheLimitReplacesTheLeastRecentOne() throws Exception {
        final OrderingStage stage = new OrderingStage(0, 2, 100);
        final List<Object> delivered = new ArrayList<Object>();
        final Inbound sink = collector(delivered);
        stage.inbound(received("a", "b", 4, 1, 1, 2, "a2"), sink);   // held: 0 expected
        stage.inbound(received("a", "b", 4, 1, 1, 1, "a1"), sink);   // held
        stage.inbound(received("c", "b", 4, 1, 1, 0, "c0"), sink);
        assertEquals("[c0]", delivered.toString());
        stage.inbound(received("d", "b", 4, 1, 1, 0, "d0"), sink);   // replaces flow a
        assertEquals("[c0, a1, a2, d0]", delivered.toString());
        // Flow a is tracked again from the start, as after a restart of its
        // sender: its next message waits for sequence 0 (no gap timeout here).
        stage.inbound(received("a", "b", 4, 1, 1, 3, "a3"), sink);
        assertEquals("[c0, a1, a2, d0]", delivered.toString());
    }

    /**
     * A message that takes the held messages beyond the limit makes its own
     * flow resume from the lowest message held; other flows keep waiting.
     */
    @Test
    public void heldMessagesBeyondTheLimitReleaseTheirOwnFlow() throws Exception {
        final OrderingStage stage = new OrderingStage(0, 100, 3);
        final List<Object> delivered = new ArrayList<Object>();
        final Inbound sink = collector(delivered);
        stage.inbound(received("a", "b", 4, 1, 1, 1, "a1"), sink);
        stage.inbound(received("a", "b", 4, 1, 1, 2, "a2"), sink);
        stage.inbound(received("c", "b", 4, 1, 1, 2, "c2"), sink);   // three held
        assertEquals("[]", delivered.toString());
        stage.inbound(received("c", "b", 4, 1, 1, 3, "c3"), sink);   // a fourth
        assertEquals("[c2, c3]", delivered.toString());
        stage.inbound(received("c", "b", 4, 1, 1, 4, "c4"), sink);   // in order now
        stage.inbound(received("a", "b", 4, 1, 1, 0, "a0"), sink);   // fills a's gap
        assertEquals("[c2, c3, c4, a0, a1, a2]", delivered.toString());
    }

    /**
     * On the way down, a new flow beyond the limit replaces the least recently
     * used one, whose sequence then starts again at 0.
     */
    @Test
    public void outgoingFlowsBeyondTheLimitStartAgain() throws Exception {
        final OrderingStage stage = new OrderingStage(0, 2, 100);
        final Outbound sink = e -> {
        };
        final Exchange a0 = exchange(header("a", "b", 4, 1, 1), "a0");
        final Exchange a1 = exchange(header("a", "b", 4, 1, 1), "a1");
        final Exchange c0 = exchange(header("a", "c", 4, 1, 1), "c0");
        final Exchange d0 = exchange(header("a", "d", 4, 1, 1), "d0");
        final Exchange again = exchange(header("a", "b", 4, 1, 1), "again");
        stage.outbound(a0, sink);
        stage.outbound(a1, sink);
        stage.outbound(c0, sink);
        stage.outbound(d0, sink);      // replaces flow a->b
        stage.outbound(again, sink);
        assertEquals(1, seqOf(a1));
        assertEquals(0, seqOf(d0));
        assertEquals(0, seqOf(again));
    }

    @Test(expected = IllegalArgumentException.class)
    public void theLimitsMustBePositive() {
        new OrderingStage(0, 0, 1);
    }

    private static Exchange received(final String from, final String to, final int area,
            final int service, final int operation, final int seq, final Object body) {
        final MALMessageHeader h = header(from, to, area, service, operation);
        final Exchange e = exchange(h, body);
        OrderSeq.write(e.supplements(), new UShort(seq));
        return e;
    }
}

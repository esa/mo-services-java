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
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.Downlink;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;
import org.ccsds.moims.mo.mal.transport.chain.Uplink;
import static org.junit.Assert.assertEquals;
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
        final Downlink sink = new Downlink() {
            @Override
            public void forward(final Exchange e) {
            }
        };
        final Exchange a0 = exchange(header("a", "b", 4, 1, 1), "a0");
        final Exchange b0 = exchange(header("a", "b", 4, 1, 2), "b0"); // different operation = different flow
        final Exchange a1 = exchange(header("a", "b", 4, 1, 1), "a1");
        final Exchange a2 = exchange(header("a", "b", 4, 1, 1), "a2");
        final Exchange b1 = exchange(header("a", "b", 4, 1, 2), "b1");

        stage.down(a0, sink);
        stage.down(b0, sink);
        stage.down(a1, sink);
        stage.down(a2, sink);
        stage.down(b1, sink);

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
        final Uplink sink = new Uplink() {
            @Override
            public void deliver(final Exchange e) {
                delivered.add(e.body());
            }
        };

        stage.up(received("a", "b", 4, 1, 1, 2, "m2"), sink); // out of order
        assertEquals("[]", delivered.toString());             // held behind 0,1
        stage.up(received("a", "b", 4, 1, 1, 0, "m0"), sink);
        assertEquals("[m0]", delivered.toString());           // 0 released, 2 still held
        stage.up(received("a", "b", 4, 1, 1, 1, "m1"), sink);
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
        final Uplink sink = new Uplink() {
            @Override
            public void deliver(final Exchange e) {
                delivered.add(e.body());
            }
        };

        stage.up(received("a", "b", 4, 1, 1, 1, "A1"), sink);  // flow A gap at 0
        stage.up(received("a", "b", 4, 1, 2, 0, "B0"), sink);  // flow B delivers
        stage.up(received("a", "b", 4, 1, 2, 1, "B1"), sink);  // flow B delivers
        assertEquals("[B0, B1]", delivered.toString());        // A still blocked
        stage.up(received("a", "b", 4, 1, 1, 0, "A0"), sink);  // fills A's gap
        assertEquals("[B0, B1, A0, A1]", delivered.toString());
    }

    /**
     * A message with no orderSeq (ordering not enabled) passes straight through.
     */
    @Test
    public void unorderedMessagesPassThrough() throws MALException {
        final OrderingStage stage = new OrderingStage();
        final List<Object> delivered = new ArrayList<Object>();
        final Uplink sink = new Uplink() {
            @Override
            public void deliver(final Exchange e) {
                delivered.add(e.body());
            }
        };
        stage.up(exchange(header("a", "b", 4, 1, 1), "x"), sink);
        assertEquals("[x]", delivered.toString());
    }

    private static Exchange received(final String from, final String to, final int area,
            final int service, final int operation, final int seq, final Object body) {
        final MALMessageHeader h = header(from, to, area, service, operation);
        final Exchange e = exchange(h, body);
        OrderSeq.write(e.supplements(), new UShort(seq));
        return e;
    }
}

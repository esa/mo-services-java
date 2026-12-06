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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import org.ccsds.moims.mo.mal.transport.chain.Priority;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.Test;

/**
 * End-to-end tests for {@link ChainBuilder} / {@link Chain} over the in-process
 * {@link LoopbackLinkDriver}. Delivery is asynchronous (egress writer, link
 * reader, delivery thread), so tests wait for it.
 */
public class ChainRoundTripTest {

    /**
     * A message sent down the chain is encoded, echoed by the loopback link, and
     * decoded back on the way up to the MAL delivery point, unchanged.
     */
    @Test
    public void messageRoundTripsThroughTheChain() throws Exception {
        final List<Object> delivered = new CopyOnWriteArrayList<Object>();
        final CountDownLatch done = new CountDownLatch(1);
        final Chain chain = ChainBuilder.over(new LoopbackLinkDriver())
                .stage(new StringCodecStage())
                .deliveringTo(collecting(delivered, done))
                .build();
        try {
            chain.send(chain.outbound(null, "hello transport chain"));
            assertTrue("not delivered", done.await(10, TimeUnit.SECONDS));
        } finally {
            chain.close();
        }
        assertEquals(1, delivered.size());
        assertEquals("hello transport chain", delivered.get(0));
    }

    /**
     * The build fails when a stage requires a capability the link does not
     * provide.
     */
    @Test
    public void buildRejectsMissingCapability() {
        final LoopbackLinkDriver framedOnly = new LoopbackLinkDriver(Capability.FRAMED);
        try {
            ChainBuilder.over(framedOnly)
                    .stage(new StringCodecStage(CapabilitySet.of(Capability.STREAMING)))
                    .deliveringTo(collecting(new CopyOnWriteArrayList<Object>(), new CountDownLatch(1)))
                    .build();
            fail("Expected a MALException for the missing STREAMING capability");
        } catch (MALException expected) {
            assertTrue(expected.getMessage().contains("STREAMING"));
        }
    }

    /**
     * A fresh outbound exchange reports NORMAL priority, and the resolved
     * priority follows what is written into its supplements.
     */
    @Test
    public void exchangePriorityReflectsSupplements() throws MALException {
        final Chain chain = ChainBuilder.over(new LoopbackLinkDriver())
                .deliveringTo(collecting(new CopyOnWriteArrayList<Object>(), new CountDownLatch(1)))
                .build();
        try {
            final Exchange exchange = chain.outbound(null, null);
            assertEquals(Priority.NORMAL, exchange.priority());

            Priority.write(exchange.supplements(), Priority.HIGH);
            assertEquals(Priority.HIGH, exchange.priority());
        } finally {
            chain.close();
        }
    }

    /**
     * An empty chain (no stages) still delivers inbound frames to the MAL, so
     * the builder and link wiring work without any stage in between.
     */
    @Test
    public void emptyChainDeliversRawFrame() throws Exception {
        final List<Exchange> delivered = new CopyOnWriteArrayList<Exchange>();
        final CountDownLatch done = new CountDownLatch(1);
        final Chain chain = ChainBuilder.over(new LoopbackLinkDriver())
                .deliveringTo(new Inbound() {
                    @Override
                    public void deliver(final Exchange exchange) {
                        delivered.add(exchange);
                        done.countDown();
                    }
                })
                .build();
        try {
            final Exchange out = chain.outbound(null, null);
            out.setBytes(ByteBuffer.wrap(new byte[]{1, 2, 3}));
            chain.send(out);
            assertTrue("not delivered", done.await(10, TimeUnit.SECONDS));
        } finally {
            chain.close();
        }
        assertEquals(1, delivered.size());
        assertEquals(3, delivered.get(0).bytes().remaining());
    }

    private static Inbound collecting(final List<Object> into, final CountDownLatch done) {
        return new Inbound() {
            @Override
            public void deliver(final Exchange exchange) {
                into.add(exchange.body());
                done.countDown();
            }
        };
    }
}

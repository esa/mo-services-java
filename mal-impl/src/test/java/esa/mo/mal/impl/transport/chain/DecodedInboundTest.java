/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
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

import esa.mo.mal.impl.transport.CodecStage;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/**
 * Tests the inbound entry point for messages that their link has already
 * decoded (as HTTP does), and the order sequence the codec stage keeps for a
 * link that writes the header itself.
 */
public class DecodedInboundTest {

    private static MALMessageHeader header(final int sequence) {
        final NamedValueList supplements = new NamedValueList();
        if (sequence >= 0) {
            OrderSeq.write(supplements, new UShort(sequence));
        }
        return new MALMessageHeader(new Identifier("from"), null, new Identifier("to"), null,
                null, null, null, new UShort(1), new UShort(2), new UShort(3), null, null,
                supplements);
    }

    /**
     * Decoded messages of one flow, received out of order by several threads,
     * are delivered in send order without their order sequence.
     */
    @Test(timeout = 20000)
    public void decodedMessagesAreDeliveredInFlowOrder() throws Exception {
        final int count = 400;
        final List<Integer> delivered = new CopyOnWriteArrayList<Integer>();
        final List<Boolean> sequenceVisible = new CopyOnWriteArrayList<Boolean>();
        final CountDownLatch all = new CountDownLatch(count);
        final Link link = new SilentLink();
        final Chain chain = ChainBuilder.overLink(link, CapabilitySet.EMPTY)
                .stage(new OrderingStage())
                .stage(new CodecStage(null))
                .directDelivery()
                .deliveringTo(x -> {
                    delivered.add((Integer) x.body());
                    sequenceVisible.add(OrderSeq.isPresent(x.header().getSupplements()));
                    all.countDown();
                })
                .build();

        final List<Integer> arrival = new ArrayList<Integer>();
        for (int i = 0; i < count; i++) {
            arrival.add(i);
        }
        Collections.shuffle(arrival, new Random(7));
        final int threads = 4;
        final List<Thread> receivers = new ArrayList<Thread>();
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        for (int t = 0; t < threads; t++) {
            final int first = t;
            receivers.add(new Thread(() -> {
                try {
                    for (int i = first; i < count; i += threads) {
                        final int sequence = arrival.get(i);
                        chain.inbound(link, header(sequence), Integer.valueOf(sequence));
                    }
                } catch (MALException | RuntimeException ex) {
                    failure.set(ex);
                }
            }));
        }
        for (final Thread receiver : receivers) {
            receiver.start();
        }
        for (final Thread receiver : receivers) {
            receiver.join();
        }

        assertNull(failure.get());
        assertTrue("every message is delivered", all.await(10, TimeUnit.SECONDS));
        for (int i = 0; i < count; i++) {
            assertEquals(Integer.valueOf(i), delivered.get(i));
        }
        assertFalse("the order sequence is removed", sequenceVisible.contains(Boolean.TRUE));
        chain.close();
    }

    /**
     * A decoded message without an order sequence passes straight through.
     */
    @Test(timeout = 10000)
    public void anUnorderedDecodedMessagePassesThrough() throws Exception {
        final List<Object> delivered = new CopyOnWriteArrayList<Object>();
        final Link link = new SilentLink();
        final Chain chain = ChainBuilder.overLink(link, CapabilitySet.EMPTY)
                .stage(new OrderingStage())
                .stage(new CodecStage(null))
                .directDelivery()
                .deliveringTo(x -> delivered.add(x.body()))
                .build();

        chain.inbound(link, header(-1), "unordered");

        assertEquals(Collections.singletonList("unordered"), delivered);
        chain.close();
    }

    /**
     * A decoded message needs its header and its body.
     */
    @Test(expected = IllegalArgumentException.class)
    public void aDecodedMessageWithoutHeaderIsRejected() throws Exception {
        final Link link = new SilentLink();
        final Chain chain = ChainBuilder.overLink(link, CapabilitySet.EMPTY)
                .stage(new CodecStage(null))
                .directDelivery()
                .deliveringTo(x -> {
                })
                .build();
        try {
            chain.inbound(link, null, "body");
        } finally {
            chain.close();
        }
    }

    /**
     * Once a message is encoded, its order sequence leaves the header and is
     * kept on the exchange the link is given.
     */
    @Test(timeout = 10000)
    public void theCodecStageKeepsTheOrderSequenceForTheLink() throws Exception {
        final AtomicReference<Exchange> sent = new AtomicReference<Exchange>();
        final AtomicReference<Boolean> inHeader = new AtomicReference<Boolean>();
        final Link link = new SilentLink() {
            @Override
            public void send(final ByteBuffer frame, final Exchange exchange) {
                inHeader.set(OrderSeq.isPresent(exchange.header().getSupplements()));
                sent.set(exchange);
            }
        };
        final Chain chain = ChainBuilder.overLink(link, CapabilitySet.EMPTY)
                .stage(new OrderingStage())
                .stage(new CodecStage())
                .deliveringTo(x -> {
                })
                .build();

        for (int i = 0; i < 2; i++) {
            final MALMessageHeader header = header(-1);
            final Exchange exchange = chain.outbound(header, null);
            exchange.setAttr(CodecStage.ENCODING, () -> new byte[]{1});
            chain.send(exchange).get(5, TimeUnit.SECONDS);
            assertFalse("the header has no order sequence", inHeader.get());
            assertEquals(new UShort(i), sent.get().attr(CodecStage.ORDER_SEQ));
        }
        chain.close();
    }

    /**
     * A link that accepts and discards every frame.
     */
    private static class SilentLink implements Link {

        private final URI remote = new URI("test:silent");

        @Override
        public void send(final ByteBuffer frame) {
            // discarded
        }

        @Override
        public URI remote() {
            return remote;
        }

        @Override
        public void close() {
            // nothing to release
        }
    }
}

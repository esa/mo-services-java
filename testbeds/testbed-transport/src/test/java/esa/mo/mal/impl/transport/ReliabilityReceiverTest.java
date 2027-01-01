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
package esa.mo.mal.impl.transport;

import esa.mo.mal.impl.transport.body.LazyMessageBody;
import esa.mo.mal.impl.transport.chain.ChainSettings;
import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValue;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.ULong;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import org.junit.After;
import org.junit.Test;

/**
 * Tests the receiving side of {@link Reliability} on its own, with messages
 * built by hand: the order of delivery, duplicates, the sequence wrapping at
 * 65536, a restarted sender, a gap given up on, and what the acknowledgements
 * carry.
 */
public class ReliabilityReceiverTest {

    private static final long FLOW = 42;
    private final RecordingNetwork network = new RecordingNetwork();
    private Reliability reliability;

    @After
    public void tearDown() {
        if (reliability != null) {
            reliability.close();
        }
    }

    @Test
    public void withOrderingAFlowIsDeliveredInSequenceOrder() throws Exception {
        start(true);
        receive(FLOW, 0, 2, 3, 1, 4);
        assertEquals(Arrays.asList(0L, 1L, 2L, 3L, 4L), network.delivered());
    }

    @Test
    public void withoutOrderingMessagesAreDeliveredAsTheyArrive() throws Exception {
        start(false);
        receive(FLOW, 0, 2, 3, 1, 4);
        assertEquals(Arrays.asList(0L, 2L, 3L, 1L, 4L), network.delivered());
    }

    @Test
    public void aDuplicateIsDroppedButAcknowledged() throws Exception {
        start(true);
        receive(FLOW, 0, 1);
        waitForAcknowledgements(1);
        final int before = network.acknowledgements.size();
        receive(FLOW, 1, 0);
        assertEquals(Arrays.asList(0L, 1L), network.delivered());
        assertEquals(2, reliability.duplicates());
        waitForAcknowledgements(before + 1);
    }

    @Test
    public void theSequenceWrapsAt65536() throws Exception {
        start(true);
        // A first sequence beyond the window: the receiver joins a running flow.
        receive(FLOW, 65534, 0, 65535, 1);
        assertEquals(Arrays.asList(65534L, 65535L, 0L, 1L), network.delivered());
        waitUntilAcknowledged(1);
    }

    @Test
    public void aRestartedSenderIsANewFlowNotADuplicate() throws Exception {
        start(true);
        receive(FLOW, 0, 1, 2);
        receive(FLOW + 1, 0, 1);
        assertEquals(Arrays.asList(0L, 1L, 2L, 0L, 1L), network.delivered());
        assertEquals(0, reliability.duplicates());
    }

    @Test
    public void aGapIsSkippedAfterTheReorderTimeout() throws Exception {
        start(true, ChainSettings.REORDER_TIMEOUT, "200");
        receive(FLOW, 0, 2, 3);
        assertEquals(Arrays.asList(0L), network.delivered());
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (network.delivered().size() < 3 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(Arrays.asList(0L, 2L, 3L), network.delivered());
        // The skipped message, sent again late, is not delivered.
        receive(FLOW, 1);
        assertEquals(3, network.delivered().size());
    }

    @Test
    public void anAcknowledgementCarriesTheCumulativeSequenceAndTheMask() throws Exception {
        start(true, ChainSettings.ACK_DELAY, "100");
        receive(FLOW, 0, 1, 3, 5);
        waitForAcknowledgements(1);
        final NamedValueList ack = network.acknowledgements.get(0);
        assertEquals(new ULong(BigInteger.valueOf(FLOW)), value(ack, Reliability.FLOW_ID));
        assertEquals(new UShort(1), value(ack, Reliability.ACK_SEQ));
        // Bit i is sequence ackSeq + 1 + i: 3 is bit 1, 5 is bit 3.
        assertEquals(new ULong(BigInteger.valueOf(0b1010)), value(ack, Reliability.ACK_MASK));
        assertEquals("one acknowledgement for the four messages", 1,
                network.acknowledgements.size());
    }

    /**
     * The sender of a flow may have reconnected, so the connection of its
     * latest message is the one that leads to it.
     */
    @Test
    public void anAcknowledgementGoesOverTheConnectionOfTheLatestMessage() throws Exception {
        start(true, ChainSettings.ACK_DELAY, "100");
        final ChainChannel latest = connection();
        receive(FLOW, connection(), 0);
        receive(FLOW, latest, 1);
        waitForAcknowledgements(1);
        assertSame(latest, network.connections.get(0));
    }

    @Test
    public void anAcknowledgementIsConsumedAndAMessageWithoutSequenceIsPassedOn()
            throws Exception {
        start(true);
        final NamedValueList supplements = new NamedValueList();
        supplements.add(new NamedValue(Reliability.FLOW_ID, new ULong(BigInteger.ONE)));
        supplements.add(new NamedValue(Reliability.ACK_SEQ, new UShort(0)));
        reliability.receive(message(7, supplements));
        final TransportMessage plain = message(8, new NamedValueList());
        reliability.receive(plain);
        assertEquals(Arrays.asList(8L), network.delivered());
    }

    // ---------------------------------------------------------------- helpers

    private void start(final boolean ordering, final String... settings) throws MALException {
        final Map<String, String> properties = new HashMap<>();
        properties.put("p." + ChainSettings.RELIABILITY, "true");
        properties.put("p." + ChainSettings.ORDERING, Boolean.toString(ordering));
        for (int i = 0; i + 1 < settings.length; i += 2) {
            properties.put("p." + settings[i], settings[i + 1]);
        }
        reliability = new Reliability(ChainSettings.parse(properties, "p."), network);
    }

    /**
     * Receives data messages of a flow, each identified by its sequence (as
     * its transaction identifier).
     */
    private void receive(final long flow, final int... sequences) {
        receive(flow, null, sequences);
    }

    private void receive(final long flow, final ChainChannel connection, final int... sequences) {
        for (final int seq : sequences) {
            final NamedValueList supplements = new NamedValueList();
            OrderSeq.write(supplements, new UShort(seq));
            supplements.add(new NamedValue(Reliability.FLOW_ID,
                    new ULong(BigInteger.valueOf(flow))));
            final TransportMessage message = message(seq, supplements);
            message.setConnection(connection);
            reliability.receive(message);
        }
    }

    /**
     * @return A connection that is only compared, never used.
     */
    private static ChainChannel connection() {
        return (ChainChannel) Proxy.newProxyInstance(ChainChannel.class.getClassLoader(),
                new Class<?>[]{ChainChannel.class}, (proxy, method, arguments) -> {
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static TransportMessage message(final long transaction,
            final NamedValueList supplements) {
        final MALMessageHeader header = new MALMessageHeader(new Identifier("test://sender/a"),
                new Blob(new byte[0]), new Identifier("test://receiver/b"), Time.now(),
                InteractionType.SEND, null, transaction, new UShort(1), new UShort(1),
                new UShort(1), new UOctet((short) 1), false, supplements);
        final NullStreamFactory factory = new NullStreamFactory();
        return new TransportMessage(header, LazyMessageBody.createMessageBody(header, factory,
                new Object[0]), factory, null);
    }

    private void waitForAcknowledgements(final int count) throws InterruptedException {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (network.acknowledgements.size() < count && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue("acknowledgements sent: " + network.acknowledgements.size(),
                network.acknowledgements.size() >= count);
    }

    private void waitUntilAcknowledged(final int seq) throws InterruptedException {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            final List<NamedValueList> acks = new ArrayList<>(network.acknowledgements);
            if (!acks.isEmpty()
                    && new UShort(seq).equals(value(acks.get(acks.size() - 1), Reliability.ACK_SEQ))) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("no acknowledgement of " + seq + ": " + network.acknowledgements);
    }

    private static Object value(final NamedValueList supplements, final Identifier key) {
        for (final NamedValue entry : supplements) {
            if (key.equals(entry.getName())) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * Records what the reliability layer delivers and acknowledges.
     */
    private static final class RecordingNetwork implements Reliability.Network {

        private final List<Long> delivered = new CopyOnWriteArrayList<>();
        private final List<NamedValueList> acknowledgements = new CopyOnWriteArrayList<>();
        private final List<ChainChannel> connections = new CopyOnWriteArrayList<>();

        List<Long> delivered() {
            return new ArrayList<>(delivered);
        }

        @Override
        public void transmit(final TransportMessage message) {
            final NamedValueList supplements = message.getHeader().getSupplements();
            assertNotNull(value(supplements, Reliability.ACK_SEQ));
            if (message.getConnection() != null) {
                connections.add(message.getConnection());
            }
            acknowledgements.add(supplements);
        }

        @Override
        public TransportMessage acknowledgement(final MALMessageHeader received,
                final NamedValueList supplements) {
            return message(-1, supplements);
        }

        @Override
        public void deliver(final TransportMessage message) {
            delivered.add(message.getHeader().getTransactionId());
        }

        @Override
        public void failed(final TransportMessage message, final int attempts) {
            throw new AssertionError("the receiver does not send");
        }
    }
}

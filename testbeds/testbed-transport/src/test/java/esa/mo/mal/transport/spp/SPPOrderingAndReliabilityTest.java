/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO SPP Transport Framework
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
package esa.mo.mal.transport.spp;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import esa.mo.mal.impl.transport.ChainTransport;
import esa.mo.mal.impl.transport.ReliabilityProbe;
import esa.mo.mal.impl.transport.chain.ChainSettings;
import esa.mo.testbed.transport.emulation.LinkFaults;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.ccsds.moims.mo.mal.MALArea;
import org.ccsds.moims.mo.mal.MALContextFactory;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.MALOperation;
import org.ccsds.moims.mo.mal.MALSendOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.OperationField;
import org.ccsds.moims.mo.mal.ServiceInfo;
import org.ccsds.moims.mo.mal.ServiceKey;
import org.ccsds.moims.mo.mal.structures.Attribute;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Element;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValue;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.structures.Union;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;
import org.junit.After;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Ordering and reliability over SPP with the secondary header of CCSDS
 * 524.1-W-2, which carries the MAL header supplements: messages sent from a
 * consumer to a provider over packets that are dropped, duplicated, reordered,
 * lost at random or not carried at all, each message delivered once and in
 * order; the supplements of the application; and transports of the two header
 * layouts exchanging messages.
 */
public class SPPOrderingAndReliabilityTest {

    private static final String BODY_ENCODING = "org.ccsds.moims.mo.mal.encoding.protocol.malspp";
    private static final String FIXED_BINARY = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";
    private static final String PREFIX = SPPBinding.CHAIN_PROPERTY_PREFIX;
    private static final int AREA = 4249;
    private static final int AREA_VERSION = 1;
    private static final int SERVICE = 1;
    private static final int PING = 1;
    private static final int QUALIFIER = 247;
    private static final int SEGMENT_SIZE = 512;
    private static final long RTO = 100;
    private static final long TRANSACTION = 1L;
    private static final long WAIT_SECONDS = 20;

    private final List<LoopbackSPPTransport> transports = new ArrayList<>();
    private final List<String> errors = new CopyOnWriteArrayList<>();

    @BeforeClass
    public static void registerArea() throws MALException {
        System.setProperty(BODY_ENCODING, FIXED_BINARY);
        final ServiceKey key = new ServiceKey(AREA, AREA_VERSION, new UShort(SERVICE));
        final MALOperation ping = new MALSendOperation(key, new UShort(PING),
                new Identifier("ping"), new UShort(1),
                new OperationField[]{new OperationField("data", true, Attribute.BLOB_SHORT_FORM)});
        final MALArea[] area = new MALArea[1];
        final ServiceInfo service = new ServiceInfo(key, new Identifier("SppReliabilityService"),
                new Element[0], new MALOperation[]{ping}) {
            @Override
            public MALArea getArea() {
                return area[0];
            }

            @Override
            public MOErrorException generateMOError(final int operationNumber,
                    final int errorNumber, final Object extraInfo) {
                return MALHelper.generateMOError(errorNumber, extraInfo);
            }
        };
        area[0] = new MALArea(new UShort(AREA), new Identifier("SppReliabilityArea"),
                new UOctet(AREA_VERSION), new Element[0], new ServiceInfo[]{service});
        MALContextFactory.getElementsRegistry().loadFullArea(area[0]);
        try {
            MALContextFactory.registerArea(area[0]);
        } catch (MALException alreadyRegistered) {
            // Already known to the context.
        }
    }

    @After
    public void closeTransports() throws MALException {
        for (final LoopbackSPPTransport transport : transports) {
            transport.close();
        }
    }

    /**
     * Creates a transport sending the secondary header of the given version,
     * with the given chain settings (name, value pairs, without the prefix).
     */
    private LoopbackSPPTransport transport(final int apid, final int version,
            final String... settings) throws MALException {
        final Map<String, String> properties = new HashMap<>();
        properties.put(SPPBinding.APID_QUALIFIER_PROPERTY, Integer.toString(QUALIFIER));
        properties.put(SPPBinding.APID_PROPERTY, Integer.toString(apid));
        properties.put(SPPBinding.SECONDARY_HEADER_VERSION_PROPERTY, Integer.toString(version));
        properties.put(PREFIX + ChainSettings.RTO, Long.toString(RTO));
        for (int i = 0; i < settings.length; i += 2) {
            properties.put(PREFIX + settings[i], settings[i + 1]);
        }
        final SPPConfiguration configuration = new SPPConfiguration(true, SEGMENT_SIZE,
                true, true, false, true, false, false, false, true);
        final LoopbackSPPTransport transport = new LoopbackSPPTransport(configuration,
                QUALIFIER, apid, properties);
        transport.init();
        transports.add(transport);
        return transport;
    }

    private LoopbackSPPTransport draft(final int apid, final String... settings)
            throws MALException {
        return transport(apid, SPPMessageHeader.VERSION_524_1_W_2, settings);
    }

    /**
     * A link that applies faults to each packet, as
     * {@link esa.mo.testbed.transport.emulation.FaultInjectingDriver} does to
     * each frame: a packet is dropped, delivered twice, or held back behind
     * the next one.
     */
    private static Consumer<byte[]> faulty(final LinkFaults faults) {
        final byte[][] held = new byte[1][];
        return packet -> {
            synchronized (held) {
                switch (faults.next()) {
                    case DROP:
                        break;
                    case DUPLICATE:
                        LoopbackSPPTransport.deliverToDestination(packet.clone());
                        LoopbackSPPTransport.deliverToDestination(packet.clone());
                        break;
                    case HOLD:
                        if (held[0] != null) {
                            LoopbackSPPTransport.deliverToDestination(held[0]);
                        }
                        held[0] = packet.clone();
                        return;
                    default:
                        LoopbackSPPTransport.deliverToDestination(packet);
                        break;
                }
                if (held[0] != null) {
                    final byte[] late = held[0];
                    held[0] = null;
                    LoopbackSPPTransport.deliverToDestination(late);
                }
            }
        };
    }

    /**
     * A link that delivers each pair of packets in reverse order.
     */
    private static Consumer<byte[]> swappingPairs() {
        final byte[][] held = new byte[1][];
        return packet -> {
            synchronized (held) {
                if (held[0] == null) {
                    held[0] = packet;
                    return;
                }
                LoopbackSPPTransport.deliverToDestination(packet);
                LoopbackSPPTransport.deliverToDestination(held[0]);
                held[0] = null;
            }
        };
    }

    /**
     * A consumer and a provider endpoint, and the messages the provider
     * receives.
     */
    private final class Pair {

        final LoopbackSPPTransport consumer;
        final LoopbackSPPTransport provider;
        final MALEndpoint consumerEndpoint;
        final MALEndpoint providerEndpoint;
        final BlockingQueue<MALMessage> received = new LinkedBlockingQueue<>();
        final BlockingQueue<MOErrorException> transmitErrors = new LinkedBlockingQueue<>();

        Pair(final LoopbackSPPTransport consumer, final LoopbackSPPTransport provider)
                throws MALException {
            this.consumer = consumer;
            this.provider = provider;
            providerEndpoint = provider.createEndpoint("provider", null, null);
            providerEndpoint.setMessageListener(new Listener() {
                @Override
                public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
                    received.add(message);
                }
            });
            providerEndpoint.startMessageDelivery();
            consumerEndpoint = consumer.createEndpoint("consumer", null, null);
            consumerEndpoint.setMessageListener(new Listener() {
                @Override
                public void onTransmitError(final MALEndpoint endpoint,
                        final MALMessageHeader header, final MOErrorException error,
                        final Map qosMap) {
                    transmitErrors.add(error);
                }
            });
            consumerEndpoint.startMessageDelivery();
        }

        void send(final byte[] data, final NamedValueList supplements) throws Exception {
            consumerEndpoint.sendMessage(consumerEndpoint.createMessage(new Blob(new byte[0]),
                    providerEndpoint.getURI(), Time.now(), InteractionType.SEND,
                    MALSendOperation.SEND_STAGE, TRANSACTION, new UShort(AREA),
                    new UShort(SERVICE), new UShort(PING), new UOctet((short) AREA_VERSION),
                    false, supplements, null, new Blob(data)));
        }

        /**
         * Sends messages of the given sizes, and returns their data.
         */
        List<byte[]> send(final int[] sizes) throws Exception {
            final List<byte[]> sent = new ArrayList<>();
            for (int i = 0; i < sizes.length; i++) {
                final byte[] data = new byte[sizes[i]];
                new Random(i).nextBytes(data);
                sent.add(data);
                send(data, new NamedValueList());
            }
            return sent;
        }

        /**
         * Checks that the messages arrive once each, in the order sent.
         */
        void assertReceivedInOrder(final List<byte[]> sent) throws Exception {
            for (int i = 0; i < sent.size(); i++) {
                final MALMessage message = received.poll(WAIT_SECONDS, TimeUnit.SECONDS);
                assertNotNull("message " + i + " arrives; errors " + errors, message);
                assertArrayEquals("message " + i, sent.get(i),
                        ((Blob) message.getBody().getBodyElement(0, null)).getValue());
                assertNull("the sequence is not delivered",
                        OrderSeq.read(message.getHeader().getSupplements()));
            }
            assertNull("no message arrives twice", received.poll(RTO * 5, TimeUnit.MILLISECONDS));
        }

        /**
         * Checks that the messages arrive once each, in any order: without
         * ordering, a message retransmitted arrives after those sent later.
         */
        void assertReceivedOnce(final List<byte[]> sent) throws Exception {
            final List<byte[]> expected = new ArrayList<>(sent);
            for (int i = 0; i < sent.size(); i++) {
                final MALMessage message = received.poll(WAIT_SECONDS, TimeUnit.SECONDS);
                assertNotNull((sent.size() - i) + " messages to arrive; errors " + errors,
                        message);
                final byte[] data = ((Blob) message.getBody().getBodyElement(0, null)).getValue();
                assertTrue("a message sent, not yet received",
                        expected.removeIf(each -> Arrays.equals(each, data)));
            }
            assertNull("no message arrives twice", received.poll(RTO * 5, TimeUnit.MILLISECONDS));
        }

        /**
         * Waits until the consumer has every message acknowledged.
         */
        void assertAllAcknowledged() throws Exception {
            final ChainTransport sender = consumer.chainTransport();
            final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            while (ReliabilityProbe.unacknowledged(sender) > 0 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertEquals("every message is acknowledged", 0,
                    ReliabilityProbe.unacknowledged(sender));
            assertEquals("no message is given up", 0, ReliabilityProbe.failures(sender));
            assertEquals("[]", errors.toString());
        }
    }

    private static int[] sizes(final int count, final int size) {
        final int[] sizes = new int[count];
        Arrays.fill(sizes, size);
        return sizes;
    }

    @Test(timeout = 60000)
    public void theApplicationSupplementsCrossTheLink() throws Exception {
        final Pair pair = new Pair(draft(110), draft(210));
        final NamedValueList supplements = new NamedValueList();
        supplements.add(new NamedValue(new Identifier("site"), new Union("ground")));
        supplements.add(new NamedValue(new Identifier("pass"), new UShort(17)));
        pair.send(new byte[]{1, 2, 3}, supplements);
        final MALMessage message = pair.received.poll(WAIT_SECONDS, TimeUnit.SECONDS);
        assertNotNull(message);
        assertEquals(supplements, message.getHeader().getSupplements());
    }

    @Test(timeout = 60000)
    public void theTwoHeaderLayoutsExchangeMessages() throws Exception {
        final Pair toDraft = new Pair(transport(111, SPPMessageHeader.VERSION_524_1_B_1),
                draft(211));
        toDraft.assertReceivedInOrder(toDraft.send(new int[]{10, 3000}));
        final Pair toBlueBook = new Pair(draft(311),
                transport(411, SPPMessageHeader.VERSION_524_1_B_1));
        toBlueBook.assertReceivedInOrder(toBlueBook.send(new int[]{10, 3000}));
    }

    @Test(timeout = 60000)
    public void reliabilityRecoversDroppedPackets() throws Exception {
        final Pair pair = new Pair(draft(112, ChainSettings.RELIABILITY, "true"),
                draft(212, ChainSettings.RELIABILITY, "true"));
        final LinkFaults faults = new LinkFaults().dropNext(3);
        pair.consumer.setLink(faulty(faults));
        pair.assertReceivedOnce(pair.send(sizes(20, 10)));
        pair.assertAllAcknowledged();
        assertEquals(3, faults.dropped());
        assertTrue(ReliabilityProbe.retransmissions(pair.consumer.chainTransport()) >= 3);
    }

    @Test(timeout = 60000)
    public void reliabilityResendsAMessageWhoseSegmentIsLost() throws Exception {
        final Pair pair = new Pair(draft(113, ChainSettings.RELIABILITY, "true"),
                draft(213, ChainSettings.RELIABILITY, "true"));
        // The third packet is a middle segment of the first message.
        final int[] packet = {0};
        pair.consumer.setLink(each -> {
            if (packet[0]++ != 2) {
                LoopbackSPPTransport.deliverToDestination(each);
            }
        });
        pair.assertReceivedOnce(pair.send(new int[]{5000, 10, 3000}));
        pair.assertAllAcknowledged();
        assertTrue(ReliabilityProbe.retransmissions(pair.consumer.chainTransport()) >= 1);
    }

    @Test(timeout = 60000)
    public void duplicatedPacketsAreDeliveredOnce() throws Exception {
        final Pair pair = new Pair(draft(114, ChainSettings.RELIABILITY, "true"),
                draft(214, ChainSettings.RELIABILITY, "true"));
        pair.consumer.setLink(faulty(new LinkFaults().duplicateNext(10)));
        pair.assertReceivedOnce(pair.send(sizes(10, 10)));
        pair.assertAllAcknowledged();
        assertTrue(ReliabilityProbe.duplicates(pair.provider.chainTransport()) >= 10);
    }

    @Test(timeout = 60000)
    public void lostAcknowledgementsAreRecovered() throws Exception {
        final Pair pair = new Pair(draft(115, ChainSettings.RELIABILITY, "true"),
                draft(215, ChainSettings.RELIABILITY, "true"));
        final LinkFaults faults = new LinkFaults().dropNext(2);
        pair.provider.setLink(faulty(faults));
        pair.assertReceivedOnce(pair.send(sizes(10, 10)));
        pair.assertAllAcknowledged();
        assertEquals(2, faults.dropped());
    }

    @Test(timeout = 60000)
    public void orderingRestoresTheOrderOfReorderedPackets() throws Exception {
        // Without ordering, the link visibly reorders the messages.
        final Pair unordered = new Pair(draft(116), draft(216));
        unordered.consumer.setLink(swappingPairs());
        final List<byte[]> sent = unordered.send(sizes(10, 10));
        final List<byte[]> arrived = new ArrayList<>();
        for (int i = 0; i < sent.size(); i++) {
            final MALMessage message = unordered.received.poll(WAIT_SECONDS, TimeUnit.SECONDS);
            assertNotNull(message);
            arrived.add(((Blob) message.getBody().getBodyElement(0, null)).getValue());
        }
        assertTrue("the link reorders", !Arrays.equals(sent.get(0), arrived.get(0)));

        final Pair ordered = new Pair(draft(117, ChainSettings.ORDERING, "true"),
                draft(217, ChainSettings.ORDERING, "true"));
        ordered.consumer.setLink(swappingPairs());
        ordered.assertReceivedInOrder(ordered.send(sizes(10, 10)));
    }

    @Test(timeout = 60000)
    public void orderingAndReliabilitySurviveRandomLoss() throws Exception {
        final String[] settings = {ChainSettings.RELIABILITY, "true",
            ChainSettings.ORDERING, "true", ChainSettings.MAX_ATTEMPTS, "10"};
        final Pair pair = new Pair(draft(118, settings), draft(218, settings));
        final LinkFaults dataFaults = new LinkFaults().lossRate(0.05, 1);
        final LinkFaults ackFaults = new LinkFaults().lossRate(0.05, 2);
        pair.consumer.setLink(faulty(dataFaults));
        pair.provider.setLink(faulty(ackFaults));
        final int[] sizes = new int[30];
        for (int i = 0; i < sizes.length; i++) {
            sizes[i] = (i % 5 == 0) ? 2000 : 10;
        }
        pair.assertReceivedInOrder(pair.send(sizes));
        pair.assertAllAcknowledged();
        assertTrue("packets were lost", dataFaults.dropped() > 0);
    }

    @Test(timeout = 60000)
    public void aMessageIsGivenUpWhenTheLinkStaysDown() throws Exception {
        final Pair pair = new Pair(
                draft(119, ChainSettings.RELIABILITY, "true", ChainSettings.MAX_ATTEMPTS, "3"),
                draft(219, ChainSettings.RELIABILITY, "true"));
        pair.consumer.setLink(faulty(new LinkFaults().down(true)));
        pair.send(new byte[]{1}, new NamedValueList());
        assertNotNull("the sender is told", pair.transmitErrors.poll(WAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(1, ReliabilityProbe.failures(pair.consumer.chainTransport()));
        assertNull(pair.received.poll(RTO, TimeUnit.MILLISECONDS));
    }

    /**
     * A listener that records internal errors and ignores the rest.
     */
    private class Listener implements MALMessageListener {

        @Override
        public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
            // not used
        }

        @Override
        public void onMessages(final MALEndpoint endpoint, final MALMessage[] messages) {
            for (final MALMessage message : messages) {
                onMessage(endpoint, message);
            }
        }

        @Override
        public void onInternalError(final MALEndpoint endpoint, final Throwable cause) {
            errors.add("internal error: " + cause);
        }

        @Override
        public void onTransmitError(final MALEndpoint endpoint, final MALMessageHeader header,
                final MOErrorException error, final Map qosMap) {
            errors.add("transmit error: " + error);
        }
    }
}

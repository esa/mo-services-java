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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import esa.mo.mal.impl.transport.chain.ChainSettings;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALArea;
import org.ccsds.moims.mo.mal.MALContextFactory;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.MALOperation;
import org.ccsds.moims.mo.mal.MALRequestOperation;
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
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.structures.Union;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.junit.After;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * MAL messages end to end over two SPP transports joined in memory: a request
 * and its response, unsegmented and segmented, in order and with the packets
 * of a message reordered, with either secondary header; the result timeout and
 * endpoint supplements.
 */
public class SPPTransportRoundTripTest {

    private static final String BODY_ENCODING = "org.ccsds.moims.mo.mal.encoding.protocol.malspp";
    private static final String FIXED_BINARY = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";
    private static final int AREA = 4243;
    private static final int AREA_VERSION = 1;
    private static final int SERVICE = 1;
    private static final int REQUEST = 1;
    private static final int QUALIFIER = 247;
    private static final int SEGMENT_SIZE = 512;

    private final List<LoopbackSPPTransport> transports = new ArrayList<>();
    private final List<String> errors = new CopyOnWriteArrayList<>();

    @BeforeClass
    public static void registerArea() throws MALException {
        System.setProperty(BODY_ENCODING, FIXED_BINARY);
        final ServiceKey key = new ServiceKey(AREA, AREA_VERSION, new UShort(SERVICE));
        final MALOperation request = new MALRequestOperation(key, new UShort(REQUEST),
                new Identifier("request"), new UShort(1),
                new OperationField[]{new OperationField("data", true, Attribute.BLOB_SHORT_FORM)},
                new OperationField[]{new OperationField("data", true, Attribute.BLOB_SHORT_FORM)});
        final MALArea[] area = new MALArea[1];
        final ServiceInfo service = new ServiceInfo(key, new Identifier("SppTestService"),
                new Element[0], new MALOperation[]{request}) {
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
        area[0] = new MALArea(new UShort(AREA), new Identifier("SppTestArea"),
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

    private LoopbackSPPTransport transport(final int apid, final Map<String, String> extra)
            throws MALException {
        final Map<String, String> properties = new HashMap<>(extra);
        properties.put(SPPBinding.APID_QUALIFIER_PROPERTY, Integer.toString(QUALIFIER));
        properties.put(SPPBinding.APID_PROPERTY, Integer.toString(apid));
        final SPPConfiguration configuration = new SPPConfiguration(true, SEGMENT_SIZE,
                true, true, false, true, false, false, false, true);
        final LoopbackSPPTransport transport = new LoopbackSPPTransport(configuration,
                QUALIFIER, apid, properties);
        transport.init();
        transports.add(transport);
        return transport;
    }

    private static byte[] data(final int length, final long seed) {
        final byte[] data = new byte[length];
        new Random(seed).nextBytes(data);
        return data;
    }

    private MALMessage message(final MALEndpoint from, final URI to, final UOctet stage,
            final long transactionId, final NamedValueList supplements, final byte[] data)
            throws Exception {
        return from.createMessage(new Blob(new byte[]{9, 9}), to, Time.now(),
                InteractionType.REQUEST, stage, transactionId, new UShort(AREA),
                new UShort(SERVICE), new UShort(REQUEST), new UOctet((short) AREA_VERSION),
                false, supplements, null, new Blob(data));
    }

    /**
     * Sends requests from a consumer to a provider that echoes each one back,
     * and checks every response carries the request's data.
     */
    private void roundTrip(final LoopbackSPPTransport consumer, final LoopbackSPPTransport provider,
            final int[] sizes) throws Exception {
        final MALEndpoint providerEp = provider.createEndpoint("provider", null, null);
        providerEp.setMessageListener(new Listener() {
            @Override
            public void onMessage(final MALEndpoint ep, final MALMessage msg) {
                try {
                    final Blob data = (Blob) msg.getBody().getBodyElement(0, null);
                    ep.sendMessage(message(ep, new URI(msg.getHeader().getFrom().getValue()),
                            MALRequestOperation.REQUEST_RESPONSE_STAGE,
                            msg.getHeader().getTransactionId(), new NamedValueList(),
                            data.getValue()));
                } catch (Exception ex) {
                    errors.add("provider: " + ex);
                }
            }
        });
        providerEp.startMessageDelivery();

        final BlockingQueue<MALMessage> responses = new LinkedBlockingQueue<>();
        final MALEndpoint consumerEp = consumer.createEndpoint("consumer", null, null);
        consumerEp.setMessageListener(new Listener() {
            @Override
            public void onMessage(final MALEndpoint ep, final MALMessage msg) {
                responses.add(msg);
            }
        });
        consumerEp.startMessageDelivery();

        for (int i = 0; i < sizes.length; i++) {
            final byte[] data = data(sizes[i], i);
            consumerEp.sendMessage(message(consumerEp, providerEp.getURI(),
                    MALRequestOperation.REQUEST_STAGE, 1000 + i, new NamedValueList(), data));
            final MALMessage response = responses.poll(10, TimeUnit.SECONDS);
            assertTrue("no response to request " + i + " of " + sizes[i] + " octets; errors "
                    + errors, response != null);
            assertEquals(Long.valueOf(1000 + i), response.getHeader().getTransactionId());
            assertArrayEquals("data of request " + i + " (" + sizes[i] + " octets)", data,
                    ((Blob) response.getBody().getBodyElement(0, null)).getValue());
        }
        assertEquals("[]", errors.toString());
    }

    @Test(timeout = 60000)
    public void unsegmentedAndSegmentedMessagesMakeTheRoundTrip() throws Exception {
        final LoopbackSPPTransport consumer = transport(100, Collections.emptyMap());
        final LoopbackSPPTransport provider = transport(200, Collections.emptyMap());
        roundTrip(consumer, provider, new int[]{10, 400, 600, 5000, 70000, 3});
        assertTrue("large messages were segmented", consumer.packetsSent() > 6);
    }

    @Test(timeout = 60000)
    public void segmentedMessagesSurviveReorderedPackets() throws Exception {
        final LoopbackSPPTransport consumer = transport(101, Collections.emptyMap());
        final LoopbackSPPTransport provider = transport(201, Collections.emptyMap());
        reverseSegments(consumer, provider);
        roundTrip(consumer, provider, new int[]{5000, 20, 3000});
    }

    @Test
    public void orderingAndReliabilityRequireTheSecondaryHeaderOfTheDraft() throws Exception {
        int apid = 108;
        for (final String setting : new String[]{ChainSettings.ORDERING,
            ChainSettings.RELIABILITY}) {
            try {
                transport(apid++, Collections.singletonMap(
                        SPPBinding.CHAIN_PROPERTY_PREFIX + setting, "true"));
                fail(setting + " is accepted with the header of CCSDS 524.1-B-1");
            } catch (MALException ex) {
                assertTrue(ex.getMessage(), ex.getMessage().contains("supplements"));
                assertTrue(ex.getMessage(),
                        ex.getMessage().contains(SPPBinding.SECONDARY_HEADER_VERSION_PROPERTY));
            }
            final Map<String, String> draft = draftHeader();
            draft.put(SPPBinding.CHAIN_PROPERTY_PREFIX + setting, "true");
            transport(apid++, draft);
        }
    }

    private static Map<String, String> draftHeader() {
        final Map<String, String> properties = new HashMap<>();
        properties.put(SPPBinding.SECONDARY_HEADER_VERSION_PROPERTY,
                Integer.toString(SPPMessageHeader.VERSION_524_1_W_2));
        return properties;
    }

    @Test(timeout = 60000)
    public void unsegmentedAndSegmentedMessagesMakeTheRoundTripWithTheDraftHeader()
            throws Exception {
        final LoopbackSPPTransport consumer = transport(120, draftHeader());
        final LoopbackSPPTransport provider = transport(220, draftHeader());
        roundTrip(consumer, provider, new int[]{10, 400, 600, 5000, 70000, 3});
        assertTrue("large messages were segmented", consumer.packetsSent() > 6);
    }

    @Test(timeout = 60000)
    public void segmentedMessagesWithTheDraftHeaderSurviveReorderedPackets() throws Exception {
        final LoopbackSPPTransport consumer = transport(121, draftHeader());
        final LoopbackSPPTransport provider = transport(221, draftHeader());
        reverseSegments(consumer, provider);
        roundTrip(consumer, provider, new int[]{5000, 20, 3000});
    }

    /**
     * Holds the packets of a segmented message and delivers them reversed once
     * the last arrives.
     */
    private static void reverseSegments(final LoopbackSPPTransport... ends) {
        for (final LoopbackSPPTransport transport : ends) {
            final List<byte[]> held = new ArrayList<>();
            transport.setLink(packet -> {
                final int flags = (packet[2] & 0xC0) >> 6;
                if (flags == 3) {
                    LoopbackSPPTransport.deliverToDestination(packet);
                    return;
                }
                synchronized (held) {
                    held.add(packet);
                    if (flags == 2) {
                        Collections.reverse(held);
                        for (final byte[] each : held) {
                            LoopbackSPPTransport.deliverToDestination(each);
                        }
                        held.clear();
                    }
                }
            });
        }
    }

    /**
     * A receiver with a maximum message size refuses a longer message, in one
     * packet or in many, and goes on receiving.
     */
    @Test(timeout = 60000)
    public void aMessageBeyondTheMaximumIsRefused() throws Exception {
        final MALEndpoint consumer = transport(130, Collections.emptyMap())
                .createEndpoint("consumer", null, null);
        // A maximum, and the data of a message within it and of one beyond it
        for (final int[] sizes : new int[][]{{300, 100, 400}, {6000, 3000, 9000}}) {
            final MALEndpoint provider = transport(230 + sizes[0] / 1000,
                    Collections.singletonMap(SPPBinding.CHAIN_PROPERTY_PREFIX + "maxmessagebytes",
                            Integer.toString(sizes[0]))).createEndpoint("provider", null, null);
            final BlockingQueue<Integer> received = new LinkedBlockingQueue<>();
            provider.setMessageListener(new Listener() {
                @Override
                public void onMessage(final MALEndpoint ep, final MALMessage msg) {
                    try {
                        received.add(((Blob) msg.getBody().getBodyElement(0, null))
                                .getValue().length);
                    } catch (MALException ex) {
                        errors.add("provider: " + ex);
                    }
                }
            });
            provider.startMessageDelivery();
            for (final int size : new int[]{sizes[1], sizes[2], sizes[1] + 1}) {
                consumer.sendMessage(message(consumer, provider.getURI(),
                        MALRequestOperation.REQUEST_STAGE, size, new NamedValueList(),
                        data(size, size)));
            }
            assertEquals((Integer) sizes[1], received.poll(10, TimeUnit.SECONDS));
            assertEquals("the message after the refused one", (Integer) (sizes[1] + 1),
                    received.poll(10, TimeUnit.SECONDS));
        }
        assertEquals("[]", errors.toString());
    }

    @Test(timeout = 60000)
    public void sequenceCountsOnTheWireHaveNoGaps() throws Exception {
        final LoopbackSPPTransport consumer = transport(105, Collections.emptyMap());
        final LoopbackSPPTransport provider = transport(205, Collections.emptyMap());
        final List<Integer> counts = new CopyOnWriteArrayList<>();
        consumer.setLink(packet -> {
            counts.add(ByteBuffer.wrap(packet).getShort(2) & 0x3FFF);
            LoopbackSPPTransport.deliverToDestination(packet);
        });
        roundTrip(consumer, provider, new int[]{10, 5000, 10, 3000, 10});
        for (int i = 1; i < counts.size(); i++) {
            assertEquals("count of packet " + i + " in " + counts,
                    (counts.get(i - 1) + 1) & 0x3FFF, (int) counts.get(i));
        }
    }

    @Test(timeout = 60000)
    public void theEndpointSupplementsAreAddedToEachMessage() throws Exception {
        final LoopbackSPPTransport transport = transport(102, Collections.emptyMap());
        final NamedValueList endpointSupplements = new NamedValueList();
        endpointSupplements.add(new NamedValue(new Identifier("site"), new Union("ground")));
        final MALEndpoint ep = transport.createEndpoint("ep", null, endpointSupplements);
        final NamedValueList own = new NamedValueList();
        own.add(new NamedValue(new Identifier("trace"), new Union("t1")));
        final MALMessage msg = message(ep, new URI("malspp:" + QUALIFIER + "/1/1"),
                MALRequestOperation.REQUEST_STAGE, 1, own, new byte[1]);
        final NamedValueList supplements = msg.getHeader().getSupplements();
        assertEquals(2, supplements.size());
        assertEquals(new Identifier("site"), supplements.get(0).getName());
        assertEquals(new Identifier("trace"), supplements.get(1).getName());
    }

    @Test
    public void theResultTimeoutIsASettingWithADefault() throws Exception {
        assertEquals(SPPBinding.DEFAULT_RESULT_TIMEOUT_MILLIS,
                transport(103, Collections.emptyMap()).resultTimeoutMillis());
        final Map<String, String> set = new HashMap<>();
        set.put(SPPBinding.RESULT_TIMEOUT_PROPERTY, "2500");
        assertEquals(2500, transport(104, set).resultTimeoutMillis());
    }

    /**
     * A listener that records transmit and internal errors.
     */
    private abstract class Listener implements MALMessageListener {

        @Override
        public void onMessages(final MALEndpoint ep, final MALMessage[] msgs) {
            for (final MALMessage m : msgs) {
                onMessage(ep, m);
            }
        }

        @Override
        public void onInternalError(final MALEndpoint ep, final Throwable err) {
            errors.add("internal error: " + err);
        }

        @Override
        public void onTransmitError(final MALEndpoint ep, final MALMessageHeader header,
                final MOErrorException err, final Map qosMap) {
            errors.add("transmit error: " + err);
        }
    }
}

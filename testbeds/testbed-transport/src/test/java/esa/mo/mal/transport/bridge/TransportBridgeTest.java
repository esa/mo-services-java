/* ----------------------------------------------------------------------------
 * Copyright (C) 2027      European Space Agency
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
package esa.mo.mal.transport.bridge;

import esa.mo.mal.impl.transport.ChainTransport;
import esa.mo.mal.impl.transport.Endpoint;
import esa.mo.mal.impl.transport.TransportMessage;
import esa.mo.mal.impl.transport.body.LazyMessageBody;
import esa.mo.mal.impl.transport.body.NotifyBody;
import esa.mo.mal.transport.rmi.RMIBinding;
import esa.mo.mal.transport.tcpip.TCPIPBinding;
import esa.mo.mal.transport.zmtp.ZMTPBinding;
import esa.mo.mal.transport.zmtp.ZMTPURIMapping;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.MALProgressOperation;
import org.ccsds.moims.mo.mal.MALPubSubOperation;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MALSendOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.IdentifierList;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValue;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.NullableAttributeList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.structures.Union;
import org.ccsds.moims.mo.mal.structures.UpdateHeader;
import org.ccsds.moims.mo.mal.transport.MALEncodedBody;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALErrorBody;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.ccsds.moims.mo.mal.transport.MALTransport;
import org.junit.After;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * A bridge forwards the messages between a consumer on the TCP/IP transport and
 * a provider on the RMI transport, in both directions. Each of them has a
 * transport of its own, so that all messages are sent over the network.
 */
public class TransportBridgeTest {

    private static final String FIXED_BINARY = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";
    private static final String SPLIT_BINARY = "esa.mo.mal.encoder.binary.split.SplitBinaryStreamFactory";
    private static final String STRING = "esa.mo.mal.encoder.string.StringStreamFactory";
    private static final Blob CREDENTIALS = new Blob(new byte[]{1, 2, 3});
    private static final int UNKNOWN_AREA = 4999;
    private static final long TRANSACTION = 77L;

    private final List<MALTransport> transports = new ArrayList<>();

    @BeforeClass
    public static void registerTestArea() throws MALException {
        TestArea.register();
    }

    @After
    public void closeTransports() throws MALException {
        for (final MALTransport transport : transports) {
            transport.close();
        }
    }

    // ------------------------------------------------------ both directions

    @Test(timeout = 60000)
    public void aRequestAndItsResponseWithTheSameEncoding() throws Exception {
        requestAndResponse(FIXED_BINARY, FIXED_BINARY);
    }

    @Test(timeout = 60000)
    public void aRequestAndItsResponseWithDifferentEncodings() throws Exception {
        requestAndResponse(FIXED_BINARY, STRING);
    }

    /**
     * This encoding collects the Booleans of a whole stream, which for RMI
     * includes the header.
     */
    @Test(timeout = 60000)
    public void aRequestAndItsResponseWithTheSplitBinaryEncoding() throws Exception {
        requestAndResponse(SPLIT_BINARY, SPLIT_BINARY);
    }

    @Test(timeout = 60000)
    public void aRequestAndItsResponseWithTheStringEncoding() throws Exception {
        requestAndResponse(STRING, STRING);
    }

    private void requestAndResponse(final String tcpEncoding, final String rmiEncoding)
            throws Exception {
        final TransportBridge bridge = bridge(tcp(tcpEncoding), rmi(rmiEncoding));
        final Peer consumer = new Peer(tcp(tcpEncoding), "consumer");
        final Peer provider = new Peer(rmi(rmiEncoding), "provider");
        final URI address = TransportBridge.wrap(bridge.getURIA(), provider.getURI());

        consumer.request(address, new Identifier("name"), new UInteger(5));

        final MALMessage request = provider.next();
        final MALMessageHeader header = request.getHeader();
        assertEquals(TransportBridge.wrap(bridge.getURIB(), consumer.getURI()).getValue(),
                header.getFrom().getValue());
        assertEquals(provider.getURI().getValue(), header.getTo().getValue());
        assertEquals(CREDENTIALS, header.getAuthenticationId());
        assertEquals(Long.valueOf(TRANSACTION), header.getTransactionId());
        assertEquals(new UShort(TestArea.REQUEST), header.getOperation());
        assertEquals(new UOctet(TestArea.AREA_VERSION), header.getAreaVersion());
        assertEquals(2, request.getBody().getElementCount());
        assertEquals(new Identifier("name"), request.getBody().getBodyElement(0, null));
        assertEquals(new UInteger(5), request.getBody().getBodyElement(1, null));

        provider.answer(request, MALRequestOperation.REQUEST_RESPONSE_STAGE, false,
                new Identifier("reply"));

        final MALMessage response = consumer.next();
        assertEquals("The response comes from the address that the request was sent to",
                address.getValue(), response.getHeader().getFrom().getValue());
        assertEquals(consumer.getURI().getValue(), response.getHeader().getTo().getValue());
        assertEquals(Long.valueOf(TRANSACTION), response.getHeader().getTransactionId());
        assertFalse(response.getHeader().getIsErrorMessage());
        assertEquals(new Identifier("reply"), response.getBody().getBodyElement(0, null));
    }

    /**
     * The TCP/IP transport leaves an empty authentication identifier out of the
     * header.
     */
    @Test(timeout = 60000)
    public void aRequestWithoutCredentials() throws Exception {
        final TransportBridge bridge = bridge(tcp(FIXED_BINARY), rmi(FIXED_BINARY));
        final Peer consumer = new Peer(tcp(FIXED_BINARY), "consumer");
        final Peer provider = new Peer(rmi(FIXED_BINARY), "provider");
        consumer.credentials = new Blob(new byte[0]);

        consumer.request(TransportBridge.wrap(bridge.getURIA(), provider.getURI()),
                new Identifier("name"), new UInteger(5));

        assertEquals(0, provider.next().getHeader().getAuthenticationId().getLength());
    }

    @Test(timeout = 60000)
    public void theErrorOfAProvider() throws Exception {
        final TransportBridge bridge = bridge(tcp(FIXED_BINARY), rmi(STRING));
        final Peer consumer = new Peer(tcp(FIXED_BINARY), "consumer");
        final Peer provider = new Peer(rmi(STRING), "provider");

        consumer.request(TransportBridge.wrap(bridge.getURIA(), provider.getURI()),
                new Identifier("name"), new UInteger(5));
        provider.answer(provider.next(), MALRequestOperation.REQUEST_RESPONSE_STAGE, true,
                new UInteger(70123), new Union("details"));

        final MALErrorBody error = error(consumer.next());
        assertEquals(new UInteger(70123), error.getErrorNumber());
        assertEquals("details", ((Union) error.getExtraInformation()).getStringValue());
    }

    @Test(timeout = 60000)
    public void theUpdatesOfAnInteractionStayInOrder() throws Exception {
        final int count = 100;
        final TransportBridge bridge = bridge(tcp(FIXED_BINARY), rmi(FIXED_BINARY));
        final Peer consumer = new Peer(tcp(FIXED_BINARY), "consumer");
        final Peer provider = new Peer(rmi(FIXED_BINARY), "provider");

        consumer.send(TransportBridge.wrap(bridge.getURIA(), provider.getURI()),
                InteractionType.PROGRESS, MALProgressOperation.PROGRESS_STAGE, TestArea.AREA,
                TestArea.PROGRESS, null, new Identifier("name"));
        final MALMessage request = provider.next();
        for (int i = 0; i < count; i++) {
            provider.answer(request, MALProgressOperation.PROGRESS_UPDATE_STAGE, false,
                    new Identifier("update-" + i));
        }

        for (int i = 0; i < count; i++) {
            assertEquals(new Identifier("update-" + i), consumer.next().getBody().getBodyElement(0, null));
        }
    }

    /**
     * A consumer takes an update only from the connection to its broker, which
     * is the one to the bridge.
     */
    @Test(timeout = 60000)
    public void theUpdateOfASubscription() throws Exception {
        final TransportBridge bridge = bridge(tcp(FIXED_BINARY), rmi(STRING));
        final Peer consumer = new Peer(tcp(FIXED_BINARY), "consumer");
        final Peer broker = new Peer(rmi(STRING), "broker");
        final URI address = TransportBridge.wrap(bridge.getURIA(), broker.getURI());

        consumer.send(address, InteractionType.PUBSUB, MALPubSubOperation.DEREGISTER_STAGE,
                TestArea.AREA, TestArea.MONITOR, null,
                new IdentifierList(new ArrayList<>(List.of(new Identifier("subscription")))));
        final MALMessage register = broker.next();
        assertEquals("[subscription]", register.getBody().getBodyElement(0, null).toString());
        broker.answer(register, MALPubSubOperation.NOTIFY_STAGE, false,
                new Identifier("subscription"), new UpdateHeader(new Identifier("source"),
                        new IdentifierList(), new NullableAttributeList()),
                new Identifier("value"));

        final MALMessage update = consumer.next();
        final NotifyBody body = (NotifyBody) update.getBody();
        assertEquals(new Identifier("subscription"), body.getSubscriptionId());
        assertEquals(new Identifier("source"), body.getUpdateHeader().getSource());
        assertEquals(new Identifier("value"), body.getUpdateObject(0));
        assertTrue("The consumer must accept the update",
                ((Endpoint) consumer.endpoint).mayComeFrom((TransportMessage) update, address));
    }

    @Test(timeout = 60000)
    public void twoBridgesInARow() throws Exception {
        final TransportBridge first = bridge(tcp(FIXED_BINARY), rmi(STRING));
        final TransportBridge second = bridge(rmi(STRING), tcp(FIXED_BINARY));
        final Peer consumer = new Peer(tcp(FIXED_BINARY), "consumer");
        final Peer provider = new Peer(tcp(FIXED_BINARY), "provider");
        final URI address = TransportBridge.wrap(first.getURIA(),
                TransportBridge.wrap(second.getURIA(), provider.getURI()));

        consumer.request(address, new Identifier("name"), new UInteger(5));
        final MALMessage request = provider.next();
        assertEquals(TransportBridge.wrap(second.getURIB(),
                TransportBridge.wrap(first.getURIB(), consumer.getURI())).getValue(),
                request.getHeader().getFrom().getValue());
        assertEquals(new Identifier("name"), request.getBody().getBodyElement(0, null));
        provider.answer(request, MALRequestOperation.REQUEST_RESPONSE_STAGE, false,
                new Identifier("reply"));

        final MALMessage response = consumer.next();
        assertEquals(address.getValue(), response.getHeader().getFrom().getValue());
        assertEquals(new Identifier("reply"), response.getBody().getBodyElement(0, null));
    }

    // ----------------------------------------------------- unknown services

    @Test(timeout = 60000)
    public void aServiceThatTheBridgeDoesNotKnowWithTheSameEncoding() throws Exception {
        final ChainTransport providerTransport = rmi(FIXED_BINARY);
        final TransportBridge bridge = bridge(tcp(FIXED_BINARY), rmi(FIXED_BINARY));
        final Peer consumer = new Peer(tcp(FIXED_BINARY), "consumer");
        final Peer provider = new Peer(providerTransport, "provider");
        final byte[] encoded = new byte[200000];
        for (int i = 0; i < encoded.length; i++) {
            encoded[i] = (byte) i;
        }

        consumer.send(TransportBridge.wrap(bridge.getURIA(), provider.getURI()),
                InteractionType.REQUEST, MALRequestOperation.REQUEST_STAGE, UNKNOWN_AREA,
                TestArea.REQUEST, null, new MALEncodedBody(new Blob(encoded)));

        final MALMessage request = provider.next();
        assertEquals(new UShort(UNKNOWN_AREA), request.getHeader().getServiceArea());
        assertArrayEquals(encoded, ((LazyMessageBody) request.getBody())
                .takeEncodedBody(providerTransport.getStreamFactory()).getEncodedBody().getValue());
    }

    /**
     * The body cannot be converted then, and must not arrive as an empty one.
     */
    @Test(timeout = 60000)
    public void aServiceThatTheBridgeDoesNotKnowWithDifferentEncodings() throws Exception {
        final TransportBridge bridge = bridge(tcp(FIXED_BINARY), rmi(STRING));
        final Peer consumer = new Peer(tcp(FIXED_BINARY), "consumer");
        final Peer provider = new Peer(rmi(STRING), "provider");

        consumer.send(TransportBridge.wrap(bridge.getURIA(), provider.getURI()),
                InteractionType.REQUEST, MALRequestOperation.REQUEST_STAGE, UNKNOWN_AREA,
                TestArea.REQUEST, null, new MALEncodedBody(new Blob(new byte[]{1, 2, 3, 4})));

        final MALErrorBody error = error(consumer.next());
        assertEquals(MALHelper.DELIVERY_FAILED_ERROR_NUMBER, error.getErrorNumber());
        assertTrue(error.getExtraInformation().toString(),
                error.getExtraInformation().toString().contains("area " + UNKNOWN_AREA));
        assertNull("The provider must not receive the message", provider.received.poll());
    }

    // ------------------------------------------- messages not forwarded

    @Test(timeout = 60000)
    public void anUnreachableProvider() throws Exception {
        final TransportBridge bridge = bridge(rmi(STRING), tcp(FIXED_BINARY));
        final Peer consumer = new Peer(rmi(STRING), "consumer");
        final URI address = TransportBridge.wrap(bridge.getURIA(),
                new URI("maltcp://127.0.0.1:" + freePort() + "/provider"));

        consumer.request(address, new Identifier("name"), new UInteger(5));

        final MALMessage answer = consumer.next();
        assertEquals(MALHelper.DESTINATION_TRANSIENT_ERROR_NUMBER, error(answer).getErrorNumber());
        assertEquals(address.getValue(), answer.getHeader().getFrom().getValue());
        assertEquals(Long.valueOf(TRANSACTION), answer.getHeader().getTransactionId());
        assertEquals(MALRequestOperation.REQUEST_RESPONSE_STAGE,
                answer.getHeader().getInteractionStage());
    }

    @Test(timeout = 60000)
    public void anAddressWithoutAPeer() throws Exception {
        final TransportBridge bridge = bridge(tcp(FIXED_BINARY), rmi(STRING));
        final Peer consumer = new Peer(tcp(FIXED_BINARY), "consumer");

        consumer.request(bridge.getURIA(), new Identifier("name"), new UInteger(5));

        assertEquals(MALHelper.DESTINATION_UNKNOWN_ERROR_NUMBER,
                error(consumer.next()).getErrorNumber());
    }

    @Test(timeout = 60000)
    public void anAddressOfAnotherProtocol() throws Exception {
        final TransportBridge bridge = bridge(tcp(FIXED_BINARY), rmi(STRING));
        final Peer consumer = new Peer(tcp(FIXED_BINARY), "consumer");

        consumer.request(TransportBridge.wrap(bridge.getURIA(), consumer.getURI()),
                new Identifier("name"), new UInteger(5));

        final MALMessage answer = consumer.next();
        assertEquals(MALHelper.DESTINATION_UNKNOWN_ERROR_NUMBER, error(answer).getErrorNumber());
    }

    /**
     * A SEND has no answer, and the bridge goes on with the next message.
     */
    @Test(timeout = 60000)
    public void aSendThatCannotBeForwarded() throws Exception {
        final TransportBridge bridge = bridge(tcp(FIXED_BINARY), rmi(STRING));
        final Peer consumer = new Peer(tcp(FIXED_BINARY), "consumer");
        final Peer provider = new Peer(rmi(STRING), "provider");

        consumer.ping(bridge.getURIA(), null, "lost");
        consumer.ping(TransportBridge.wrap(bridge.getURIA(), provider.getURI()), null, "next");

        assertEquals(new Identifier("next"), provider.next().getBody().getBodyElement(0, null));
        assertNull("A SEND has no answer", consumer.received.poll(300, TimeUnit.MILLISECONDS));
    }

    /**
     * The messages are sent with reliability on the second transport only: its
     * failure is known after the message was sent.
     */
    @Test(timeout = 60000)
    public void aMessageWithoutAcknowledgement() throws Exception {
        final Map<String, String> reliable = new HashMap<>();
        reliable.put("org.ccsds.moims.mo.mal.transport.rmi.reliability", "true");
        reliable.put("org.ccsds.moims.mo.mal.transport.rmi.ordering", "true");
        reliable.put("org.ccsds.moims.mo.mal.transport.rmi.rto", "100");
        reliable.put("org.ccsds.moims.mo.mal.transport.rmi.maxattempts", "2");
        final TransportBridge bridge = bridge(tcp(FIXED_BINARY), rmi(FIXED_BINARY, reliable));
        final Peer consumer = new Peer(tcp(FIXED_BINARY), "consumer");
        final Peer provider = new Peer(rmi(FIXED_BINARY), "provider");
        final URI address = TransportBridge.wrap(bridge.getURIA(), provider.getURI());

        // The provider has no reliability, so it does not acknowledge the message
        consumer.request(address, new Identifier("name"), new UInteger(5));

        final MALMessage answer = consumer.next();
        assertEquals(MALHelper.DELIVERY_FAILED_ERROR_NUMBER, error(answer).getErrorNumber());
        assertEquals(address.getValue(), answer.getHeader().getFrom().getValue());
        assertEquals(Long.valueOf(TRANSACTION), answer.getHeader().getTransactionId());
    }

    // ---------------------------------------------------------- the bridge

    @Test(timeout = 60000)
    public void theSupplementsOfOneConnectionAreNotForwarded() throws Exception {
        final TransportBridge bridge = bridge(tcp(FIXED_BINARY), rmi(FIXED_BINARY));
        final Peer consumer = new Peer(tcp(FIXED_BINARY), "consumer");
        final Peer provider = new Peer(rmi(FIXED_BINARY), "provider");
        final NamedValueList supplements = new NamedValueList();
        for (final String name : new String[]{"orderSeq", "flowId", "ackSeq", "ackMask", "other"}) {
            supplements.add(new NamedValue(new Identifier(name), new Identifier("1")));
        }

        consumer.ping(TransportBridge.wrap(bridge.getURIA(), provider.getURI()), supplements, "name");

        final NamedValueList received = provider.next().getHeader().getSupplements();
        assertEquals(1, received.size());
        assertEquals(new Identifier("other"), received.get(0).getName());
    }

    @Test(timeout = 60000)
    public void aTransportWhoseAddressesCannotHoldAnotherPeer() throws Exception {
        final ChainTransport tcp = tcp(FIXED_BINARY);
        final Map<String, String> properties = properties("malzmtp", FIXED_BINARY);
        properties.put("org.ccsds.moims.mo.mal.transport.zmtp.localuri",
                "malzmtp://127.0.0.1:" + freePort());
        final ChainTransport zmtp = init(new ChainTransport("malzmtp",
                new ZMTPBinding(false, properties, new ZMTPURIMapping(properties)), properties));
        try {
            new TransportBridge(tcp, zmtp);
            fail("The bridge must refuse this transport");
        } catch (MALException ex) {
            assertTrue(ex.getMessage(), ex.getMessage().contains("cannot be bridged"));
        }
        assertNull("No endpoint is left", tcp.getEndpoint(TransportBridge.ENDPOINT_NAME));
    }

    @Test(timeout = 60000)
    public void aClosedBridgeLeavesItsTransportsOpen() throws Exception {
        final ChainTransport tcp = tcp(FIXED_BINARY);
        final TransportBridge bridge = bridge(tcp, rmi(FIXED_BINARY));
        final Peer consumer = new Peer(tcp(FIXED_BINARY), "consumer");
        final Peer provider = new Peer(rmi(FIXED_BINARY), "provider");
        final URI address = TransportBridge.wrap(bridge.getURIA(), provider.getURI());

        bridge.close();
        final Peer other = new Peer(tcp, "other");
        consumer.ping(address, null, "through the bridge");
        consumer.ping(other.getURI(), null, "direct");

        assertEquals(new Identifier("direct"), other.next().getBody().getBodyElement(0, null));
        assertNull(provider.received.poll(300, TimeUnit.MILLISECONDS));
    }

    // ------------------------------------------------------------- helpers

    private static MALErrorBody error(final MALMessage message) {
        assertTrue("The message must be an error: " + message.getHeader(),
                message.getHeader().getIsErrorMessage());
        return (MALErrorBody) message.getBody();
    }

    private static TransportBridge bridge(final MALTransport transportA,
            final MALTransport transportB) throws MALException {
        final TransportBridge bridge = new TransportBridge(transportA, transportB);
        bridge.start();
        return bridge;
    }

    private ChainTransport tcp(final String encoding) throws Exception {
        final Map<String, String> properties = properties("maltcp", encoding);
        properties.put("org.ccsds.moims.mo.mal.transport.tcpip.host", "127.0.0.1");
        properties.put("org.ccsds.moims.mo.mal.transport.tcpip.port", Integer.toString(freePort()));
        return init(new ChainTransport("maltcp", new TCPIPBinding('/', true, properties), properties));
    }

    private ChainTransport rmi(final String encoding) throws Exception {
        return rmi(encoding, new HashMap<>());
    }

    private ChainTransport rmi(final String encoding, final Map<String, String> settings)
            throws Exception {
        final Map<String, String> properties = properties("rmi", encoding);
        properties.putAll(settings);
        properties.put(RMIBinding.RMI_HOSTNAME_PROPERTY, "127.0.0.1");
        return init(new ChainTransport("rmi", new RMIBinding("rmi", properties), properties));
    }

    /**
     * The encoding of a transport is taken from the system properties when it is
     * created.
     */
    private static Map<String, String> properties(final String protocol, final String encoding) {
        System.setProperty(MALElementStreamFactory.FACTORY_PROP_NAME_PREFIX + "." + protocol, encoding);
        return new HashMap<>();
    }

    private ChainTransport init(final ChainTransport transport) throws MALException {
        transports.add(transport);
        transport.init();
        return transport;
    }

    private static int freePort() throws Exception {
        try (ServerSocket probe = new ServerSocket(0)) {
            return probe.getLocalPort();
        }
    }

    /**
     * An endpoint that keeps the messages it receives.
     */
    private static final class Peer implements MALMessageListener {

        private final BlockingQueue<MALMessage> received = new LinkedBlockingQueue<>();
        private final MALEndpoint endpoint;
        private Blob credentials = CREDENTIALS;

        Peer(final MALTransport transport, final String name) throws MALException {
            endpoint = transport.createEndpoint(name, null, null);
            endpoint.setMessageListener(this);
            endpoint.startMessageDelivery();
        }

        URI getURI() {
            return endpoint.getURI();
        }

        MALMessage next() throws InterruptedException {
            final MALMessage message = received.poll(10, TimeUnit.SECONDS);
            assertNotNull("No message arrived at " + getURI(), message);
            return message;
        }

        void request(final URI to, final Object... body) throws Exception {
            send(to, InteractionType.REQUEST, MALRequestOperation.REQUEST_STAGE, TestArea.AREA,
                    TestArea.REQUEST, null, body);
        }

        void ping(final URI to, final NamedValueList supplements, final String name)
                throws Exception {
            send(to, InteractionType.SEND, MALSendOperation.SEND_STAGE, TestArea.AREA,
                    TestArea.PING, supplements, new Identifier(name));
        }

        void send(final URI to, final InteractionType type, final UOctet stage, final int area,
                final int operation, final NamedValueList supplements, final Object... body)
                throws Exception {
            endpoint.sendMessage(endpoint.createMessage(credentials, to, Time.now(), type, stage,
                    TRANSACTION, new UShort(area), new UShort(TestArea.SERVICE),
                    new UShort(operation), new UOctet(TestArea.AREA_VERSION), false, supplements,
                    null, body));
        }

        void answer(final MALMessage message, final UOctet stage, final boolean isError,
                final Object... body) throws Exception {
            final MALMessageHeader header = message.getHeader();
            final MALMessage answer = endpoint.createMessage(credentials,
                    new URI(header.getFrom().getValue()), Time.now(), header.getInteractionType(),
                    stage, header.getTransactionId(), header.getServiceArea(), header.getService(),
                    header.getOperation(), header.getAreaVersion(), isError, null, null, body);
            ((TransportMessage) answer).setAnswerTo((TransportMessage) message);
            endpoint.sendMessage(answer);
        }

        @Override
        public void onMessage(final MALEndpoint callingEndpoint, final MALMessage message) {
            received.add(message);
        }

        @Override
        public void onMessages(final MALEndpoint callingEndpoint, final MALMessage[] messages) {
            received.addAll(List.of(messages));
        }

        @Override
        public void onInternalError(final MALEndpoint callingEndpoint, final Throwable cause) {
            // not expected
        }

        @Override
        public void onTransmitError(final MALEndpoint callingEndpoint, final MALMessageHeader header,
                final MOErrorException error, final Map qosMap) {
            // not expected
        }
    }
}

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
package esa.mo.mal.transport.tcpip;

import esa.mo.mal.impl.transport.ChainTransport;
import java.lang.reflect.Proxy;
import java.net.ServerSocket;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.ccsds.moims.mo.mal.MALContext;
import org.ccsds.moims.mo.mal.MALContextFactory;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALInteractionException;
import org.ccsds.moims.mo.mal.MALPubSubOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.UnknownException;
import org.ccsds.moims.mo.mal.provider.MALInteraction;
import org.ccsds.moims.mo.mal.provider.MALInteractionHandler;
import org.ccsds.moims.mo.mal.provider.MALProvider;
import org.ccsds.moims.mo.mal.provider.MALPublishInteractionListener;
import org.ccsds.moims.mo.mal.provider.MALPublisher;
import org.ccsds.moims.mo.mal.provider.MALRequest;
import org.ccsds.moims.mo.mal.structures.AttributeTypeList;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.IdentifierList;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.NullableAttributeList;
import org.ccsds.moims.mo.mal.structures.QoSLevel;
import org.ccsds.moims.mo.mal.structures.SessionType;
import org.ccsds.moims.mo.mal.structures.Subscription;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.structures.UpdateHeader;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.junit.After;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * A provider and its broker answer over the connection that a message arrived
 * on, whatever address the message states as its sender.
 *
 * <p>
 * The consumer does not accept connections, so only its own connection leads
 * to it. Before it connects, another peer connects and states the address of
 * the consumer.
 */
public class TCPIPReplyConnectionTest {

    private static final String PROPERTY = "org.ccsds.moims.mo.mal.";
    private static final int REGISTER = 1;
    private static final int DEREGISTER = 7;

    private final List<String> handled = new CopyOnWriteArrayList<String>();
    private MALContext context;
    private MALProvider provider;
    private Peer consumer;
    private Peer other;

    @BeforeClass
    public static void registerTestArea() throws MALException {
        TestArea.register();
        System.setProperty(PROPERTY + "transport.protocol.maltcp", TCPIPTransportFactoryImpl.class.getName());
        System.setProperty(PROPERTY + "encoding.protocol.maltcp", "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory");
    }

    @Before
    public void start() throws Exception {
        final Map<String, String> properties = new HashMap<String, String>();
        try (ServerSocket probe = new ServerSocket(0)) {
            properties.put(PROPERTY + "transport.tcpip.host", "127.0.0.1");
            properties.put(PROPERTY + "transport.tcpip.port", Integer.toString(probe.getLocalPort()));
        }
        context = MALContextFactory.newFactory().createMALContext(properties);
        provider = provider();
        consumer = new Peer();
        other = new Peer();
        other.from = consumer.endpoint.getURI();

        other.send(provider.getURI(), InteractionType.SEND, null, 1L, TestArea.PING, new Identifier("first"));
        waitUntil("The other peer did not connect", () -> handled.contains("handleSend"));
    }

    @After
    public void stop() throws MALException {
        consumer.transport.close();
        other.transport.close();
        context.close();
    }

    @Test(timeout = 60000)
    public void aReplyGoesToTheSenderOfTheRequest() throws Exception {
        consumer.send(provider.getURI(), InteractionType.REQUEST, 1, 7L, TestArea.REQUEST,
                new Identifier("name"), new UInteger(1));

        waitUntil("The consumer got no reply", () -> !consumer.received.isEmpty());
        assertEquals("[REQUEST 2 of 7]", consumer.received.toString());
        assertEquals("What the other peer got", "[]", other.received.toString());
    }

    /**
     * The peers choose the transaction identifiers too, so the other one can
     * have a request open with the same address and the same transaction.
     */
    @Test(timeout = 60000)
    public void theSameTransactionOfTwoPeersIsAnsweredToEach() throws Exception {
        other.send(provider.getURI(), InteractionType.REQUEST, 1, 7L, TestArea.REQUEST,
                new Identifier("name"), new UInteger(1));
        consumer.send(provider.getURI(), InteractionType.REQUEST, 1, 7L, TestArea.REQUEST,
                new Identifier("name"), new UInteger(1));

        waitUntil("A reply is missing", () -> !consumer.received.isEmpty() && !other.received.isEmpty());
        assertEquals("[REQUEST 2 of 7]", consumer.received.toString());
        assertEquals("[REQUEST 2 of 7]", other.received.toString());
    }

    @Test(timeout = 60000)
    public void anErrorGoesToTheSenderOfTheMessage() throws Exception {
        consumer.send(provider.getURI(), InteractionType.SUBMIT, 1, 8L, TestArea.SUBMIT, new UInteger(1));
        waitUntil("The consumer got no error of the provider", () -> consumer.received.size() == 1);

        // The transport itself answers this one
        consumer.send(new URI(provider.getURI().getValue() + "-unknown"), InteractionType.SUBMIT, 1, 9L,
                TestArea.SUBMIT, new UInteger(1));
        waitUntil("The consumer got no error of the transport", () -> consumer.received.size() == 2);

        assertEquals("[SUBMIT 2 of 8 error, SUBMIT 2 of 9 error]", consumer.received.toString());
        assertEquals("What the other peer got", "[]", other.received.toString());
    }

    @Test(timeout = 60000)
    public void anUpdateGoesToTheSubscriber() throws Exception {
        final MALPublisher publisher = publisher();
        subscribe(consumer, 10L);

        publish(publisher);

        waitUntil("The consumer got no update", () -> consumer.received.size() == 2);
        assertEquals("[PUBSUB 2 of 10, PUBSUB 6 of 10]", consumer.received.toString());
        assertEquals("What the other peer got", "[]", other.received.toString());
    }

    /**
     * The other peer has subscriptions of its own, also with the address and
     * the subscription identifier of the consumer.
     */
    @Test(timeout = 60000)
    public void aPeerCannotChangeTheSubscriptionOfAnother() throws Exception {
        final MALPublisher publisher = publisher();
        subscribe(consumer, 10L);
        subscribe(other, 11L);
        final IdentifierList subscriptions = new IdentifierList();
        subscriptions.add(new Identifier("subscription"));
        other.send(provider.getBrokerURI(), InteractionType.PUBSUB, DEREGISTER, 12L, TestArea.MONITOR, subscriptions);
        waitUntil("The other peer did not deregister", () -> other.received.contains("PUBSUB 8 of 12"));

        publish(publisher);

        waitUntil("The consumer got no update", () -> consumer.received.size() == 2);
        assertEquals("[PUBSUB 2 of 10, PUBSUB 6 of 10]", consumer.received.toString());
        assertEquals("[PUBSUB 2 of 11, PUBSUB 8 of 12]", other.received.toString());
    }

    @Test(timeout = 60000)
    public void aPeerThatDisconnectsDoesNotEndTheSubscriptionOfAnother() throws Exception {
        final MALPublisher publisher = publisher();
        subscribe(consumer, 10L);
        final int connections = connections();
        other.transport.close();
        waitUntil("The other peer did not disconnect", () -> connections() < connections);
        // The provider reports the lost peer after it drops the connection
        Thread.sleep(300);

        publish(publisher);

        waitUntil("The consumer got no update", () -> consumer.received.size() == 2);
    }

    @Test(timeout = 60000)
    public void theUpdatesOfADisconnectedSubscriberGoToNobody() throws Exception {
        final MALPublisher publisher = publisher();
        subscribe(consumer, 10L);
        final int connections = connections();
        consumer.transport.close();
        waitUntil("The consumer did not disconnect", () -> connections() < connections);

        publish(publisher);
        // The updates of the other peer come after those of the consumer
        subscribe(other, 11L);
        publish(publisher);

        waitUntil("The other peer got no update of its own", () -> other.received.size() == 2);
        assertEquals("[PUBSUB 2 of 11, PUBSUB 6 of 11]", other.received.toString());
    }

    // ------------------------------------------------------------ helpers

    private interface Condition {

        boolean holds();
    }

    private static void waitUntil(final String otherwise, final Condition condition) throws InterruptedException {
        final long deadline = System.nanoTime() + 5_000_000_000L;
        while (!condition.holds()) {
            assertTrue(otherwise, System.nanoTime() < deadline);
            Thread.sleep(10);
        }
    }

    private int connections() {
        try {
            final ChainTransport transport = (ChainTransport) context.getTransport("maltcp");
            return ((TCPIPBinding) transport.getBinding()).chainConnectionCount();
        } catch (MALException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void subscribe(final Peer peer, final long transaction) throws Exception {
        peer.send(provider.getBrokerURI(), InteractionType.PUBSUB, REGISTER, transaction, TestArea.MONITOR,
                new Subscription(new Identifier("subscription"), null, null, null));
        waitUntil("The subscription was not acknowledged",
                () -> peer.received.contains("PUBSUB 2 of " + transaction));
    }

    private MALPublisher publisher() throws Exception {
        final MALPublisher publisher = provider.createPublisher((MALPubSubOperation) TestArea.service()
                .getOperationByNumber(new UShort(TestArea.MONITOR)), new IdentifierList(), SessionType.LIVE,
                new Identifier("LIVE"), QoSLevel.ASSURED, new HashMap<Object, Object>(), new NamedValueList());
        publisher.register(new IdentifierList(), new AttributeTypeList(),
                (MALPublishInteractionListener) Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[]{MALPublishInteractionListener.class}, (proxy, method, arguments) -> null));
        return publisher;
    }

    private static void publish(final MALPublisher publisher) throws Exception {
        publisher.publish(new UpdateHeader(new Identifier("source"), new IdentifierList(),
                new NullableAttributeList()), new Identifier("value"));
    }

    /**
     * @return A provider with its own broker, which answers a REQUEST, and
     * returns an error to a SUBMIT.
     */
    private MALProvider provider() throws MALException {
        final MALInteractionHandler handler = (MALInteractionHandler) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{MALInteractionHandler.class}, (proxy, method, arguments) -> {
                    handled.add(method.getName());
                    if (arguments[0] instanceof MALInteraction) {
                        // As the generated providers do
                        ((MALInteraction) arguments[0]).getOperation();
                    }
                    if (method.getName().equals("handleRequest")) {
                        ((MALRequest) arguments[0]).sendResponse(new Identifier("reply"));
                    } else if (method.getName().equals("handleSubmit")) {
                        throw new MALInteractionException(new UnknownException(null));
                    }
                    return null;
                });
        return context.createProviderManager().createProvider("provider", "maltcp", TestArea.service(),
                new Blob(new byte[0]), handler, new QoSLevel[]{QoSLevel.ASSURED}, new UInteger(1), null, true,
                null, new NamedValueList());
    }

    /**
     * A client, as a bare transport endpoint, which keeps the messages that it
     * receives. It can state the address of another one as its own.
     */
    private static final class Peer implements MALMessageListener {

        private final List<String> received = new CopyOnWriteArrayList<String>();
        private final ChainTransport transport;
        private final MALEndpoint endpoint;
        private URI from;

        Peer() throws MALException {
            final Map<String, String> properties = new HashMap<String, String>();
            transport = new ChainTransport("maltcp", new TCPIPBinding('/', true, properties), properties);
            transport.init();
            endpoint = transport.createEndpoint("consumer", null, null);
            endpoint.setMessageListener(this);
            endpoint.startMessageDelivery();
            from = endpoint.getURI();
        }

        void send(final URI to, final InteractionType type, final Integer stage, final long transaction,
                final int operation, final Object... body) throws Exception {
            final MALMessage message = endpoint.createMessage(new Blob(), to, Time.now(), type,
                    (stage == null) ? null : new UOctet(stage.shortValue()), transaction,
                    new UShort(TestArea.AREA), new UShort(TestArea.SERVICE), new UShort(operation),
                    new UOctet(TestArea.AREA_VERSION), false, new NamedValueList(), null, body);
            message.getHeader().setFrom(new Identifier(from.getValue()));
            endpoint.sendMessage(message);
        }

        @Override
        public void onMessage(final MALEndpoint to, final MALMessage message) {
            final MALMessageHeader header = message.getHeader();
            received.add(header.getInteractionType() + " " + header.getInteractionStage() + " of "
                    + header.getTransactionId() + (header.getIsErrorMessage() ? " error" : ""));
        }

        @Override
        public void onMessages(final MALEndpoint to, final MALMessage[] messages) {
            for (final MALMessage message : messages) {
                onMessage(to, message);
            }
        }

        @Override
        public void onInternalError(final MALEndpoint to, final Throwable error) {
            received.add("internal error " + error);
        }

        @Override
        public void onTransmitError(final MALEndpoint to, final MALMessageHeader header,
                final MOErrorException error, final Map qos) {
            received.add("transmit error " + error);
        }
    }
}

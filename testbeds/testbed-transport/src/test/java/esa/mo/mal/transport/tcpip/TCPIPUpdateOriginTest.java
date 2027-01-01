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
import java.util.function.BooleanSupplier;
import org.ccsds.moims.mo.mal.InternalException;
import org.ccsds.moims.mo.mal.MALContext;
import org.ccsds.moims.mo.mal.MALContextFactory;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALPubSubOperation;
import org.ccsds.moims.mo.mal.MALSendOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.consumer.MALConsumer;
import org.ccsds.moims.mo.mal.consumer.MALInteractionListener;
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
import org.ccsds.moims.mo.mal.transport.MALNotifyBody;
import org.junit.After;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * A consumer takes the updates of a subscription only from the broker that it
 * subscribed to, whatever address a message states as its sender.
 *
 * <p>
 * The consumer accepts connections, so that any peer can send it a message. The
 * brokers are bare endpoints. The forger knows all that an update needs: the
 * addresses, the subscription identifier and the transaction identifier.
 */
public class TCPIPUpdateOriginTest {

    private static final String PROPERTY = "org.ccsds.moims.mo.mal.";
    private static final int REGISTER = 1;
    private static final int NOTIFY = 6;

    /**
     * What the listeners of the consumers were told.
     */
    private final List<String> told = new CopyOnWriteArrayList<String>();
    private MALContext context;
    private Peer broker;
    private Peer forger;

    @BeforeClass
    public static void registerTestArea() throws MALException {
        TestArea.register();
        System.setProperty(PROPERTY + "transport.protocol.maltcp", TCPIPTransportFactoryImpl.class.getName());
        System.setProperty(PROPERTY + "encoding.protocol.maltcp", "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory");
    }

    @Before
    public void start() throws Exception {
        context = MALContextFactory.newFactory().createMALContext(onFreePort());
        broker = new Peer();
        forger = new Peer();
        forger.from = broker.endpoint.getURI();
    }

    @After
    public void stop() throws MALException {
        broker.transport.close();
        forger.transport.close();
        context.close();
    }

    @Test(timeout = 60000)
    public void anUpdateOfAnotherPeerIsIgnored() throws Exception {
        final MALConsumer consumer = consumer(broker.endpoint.getURI());
        subscribe(consumer, "subscription", broker);

        forger.update(consumer.getURI(), broker.transaction(), "subscription", "forged");
        Thread.sleep(500);
        broker.update(consumer.getURI(), broker.transaction(), "subscription", "real");

        waitUntil("The consumer got no update", () -> told.contains("subscription: real"));
        assertEquals("[subscription: real]", told.toString());
    }

    /**
     * The consumer opened the connection of the forger too, but not to
     * subscribe.
     */
    @Test(timeout = 60000)
    public void anUpdateOfAnotherProviderOfTheConsumerIsIgnored() throws Exception {
        final MALConsumer consumer = consumer(broker.endpoint.getURI());
        subscribe(consumer, "subscription", broker);
        consumer(forger.endpoint.getURI()).send((MALSendOperation) TestArea.service()
                .getOperationByNumber(new UShort(TestArea.PING)), new Identifier("name"));
        waitUntil("The consumer did not connect to the other provider", () -> !forger.received.isEmpty());

        forger.update(consumer.getURI(), broker.transaction(), "subscription", "forged");
        Thread.sleep(500);
        broker.update(consumer.getURI(), broker.transaction(), "subscription", "real");

        waitUntil("The consumer got no update", () -> told.contains("subscription: real"));
        assertEquals("[subscription: real]", told.toString());
    }

    @Test(timeout = 60000)
    public void anErrorOfAnotherPeerDoesNotEndTheSubscription() throws Exception {
        final MALConsumer consumer = consumer(broker.endpoint.getURI());
        subscribe(consumer, "subscription", broker);

        forger.updateError(consumer.getURI(), broker.transaction());
        Thread.sleep(500);
        broker.update(consumer.getURI(), broker.transaction(), "subscription", "real");

        waitUntil("The consumer got no update", () -> told.contains("subscription: real"));
        assertEquals("[subscription: real]", told.toString());
    }

    /**
     * Both consumers have the same endpoint, and thus the same address.
     */
    @Test(timeout = 60000)
    public void anErrorOfABrokerEndsOnlyTheSubscriptionsToThatBroker() throws Exception {
        final MALConsumer consumer = consumer(broker.endpoint.getURI());
        subscribe(consumer, "first", broker);
        final MALConsumer same = consumer(forger.endpoint.getURI());
        assertEquals(consumer.getURI(), same.getURI());
        // An honest broker in this test
        forger.from = forger.endpoint.getURI();
        subscribe(same, "second", forger);

        broker.updateError(consumer.getURI(), broker.transaction());
        waitUntil("The consumer got no error", () -> !told.isEmpty());
        broker.update(consumer.getURI(), broker.transaction(), "first", "late");
        Thread.sleep(500);
        forger.update(consumer.getURI(), forger.transaction(), "second", "real");

        waitUntil("The consumer got no update", () -> told.contains("second: real"));
        assertEquals("[first: error, second: real]", told.toString());
    }

    /**
     * The messages of a broker in the process of its consumer have no
     * connection at all.
     */
    @Test(timeout = 60000)
    public void anUpdateOfAPeerForABrokerOfThisProcessIsIgnored() throws Exception {
        final URI local = context.createBrokerManager().createBrokerBinding(null, "broker", "maltcp",
                new Blob(new byte[0]), new QoSLevel[]{QoSLevel.ASSURED}, new UInteger(1),
                new HashMap<Object, Object>(), new NamedValueList()).getURI();
        final MALConsumer consumer = consumer(local);
        final long transaction = subscribe(consumer, "subscription").getHeader().getTransactionId();
        forger.from = local;

        forger.update(consumer.getURI(), transaction, "subscription", "forged");
        Thread.sleep(500);

        assertEquals("[]", told.toString());
    }

    // ------------------------------------------------------------ helpers

    private static void waitUntil(final String otherwise, final BooleanSupplier condition) throws InterruptedException {
        final long deadline = System.nanoTime() + 5_000_000_000L;
        while (!condition.getAsBoolean()) {
            assertTrue(otherwise, System.nanoTime() < deadline);
            Thread.sleep(10);
        }
    }

    private MALConsumer consumer(final URI provider) throws MALException {
        return context.createConsumerManager().createConsumer("consumer", provider, provider,
                TestArea.service(), new Blob(new byte[0]), new IdentifierList(), new Identifier("network"),
                SessionType.LIVE, new Identifier("LIVE"), QoSLevel.ASSURED, new HashMap<Object, Object>(),
                new UInteger(0), new NamedValueList());
    }

    private void subscribe(final MALConsumer consumer, final String id, final Peer to) throws Exception {
        subscribe(consumer, id);
        waitUntil("The broker got no subscription", () -> !to.received.isEmpty());
    }

    private MALMessage subscribe(final MALConsumer consumer, final String id) throws Exception {
        final MALInteractionListener listener = (MALInteractionListener) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{MALInteractionListener.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("notifyReceived")) {
                        told.add(id + ": " + ((MALNotifyBody) arguments[1]).getBodyElement(2, null));
                    } else if (method.getName().equals("notifyErrorReceived")) {
                        told.add(id + ": error");
                    }
                    return null;
                });
        return consumer.asyncRegister((MALPubSubOperation) TestArea.service()
                .getOperationByNumber(new UShort(TestArea.MONITOR)),
                new Subscription(new Identifier(id), null, null, null), listener);
    }

    private static Map<String, String> onFreePort() throws Exception {
        final Map<String, String> properties = new HashMap<String, String>();
        try (ServerSocket probe = new ServerSocket(0)) {
            properties.put(PROPERTY + "transport.tcpip.host", "127.0.0.1");
            properties.put(PROPERTY + "transport.tcpip.port", Integer.toString(probe.getLocalPort()));
        }
        return properties;
    }

    /**
     * A broker, as a bare transport endpoint that accepts connections. It can
     * state the address of another one as its own.
     */
    private static final class Peer implements MALMessageListener {

        private final List<MALMessage> received = new CopyOnWriteArrayList<MALMessage>();
        private final ChainTransport transport;
        private final MALEndpoint endpoint;
        private URI from;

        Peer() throws Exception {
            final Map<String, String> properties = onFreePort();
            transport = new ChainTransport("maltcp", new TCPIPBinding('/', true, properties), properties);
            transport.init();
            endpoint = transport.createEndpoint("broker", null, null);
            endpoint.setMessageListener(this);
            endpoint.startMessageDelivery();
            from = endpoint.getURI();
        }

        /**
         * @return The transaction of the subscription.
         */
        long transaction() {
            for (final MALMessage message : received) {
                final MALMessageHeader header = message.getHeader();
                if (header.getInteractionType().equals(InteractionType.PUBSUB)
                        && header.getInteractionStage().getValue() == REGISTER) {
                    return header.getTransactionId();
                }
            }
            throw new AssertionError("There is no subscription");
        }

        void update(final URI to, final long transaction, final String subscription, final String value)
                throws Exception {
            send(to, transaction, false, new Identifier(subscription), new UpdateHeader(new Identifier("source"),
                    new IdentifierList(), new NullableAttributeList()), new Identifier(value));
        }

        void updateError(final URI to, final long transaction) throws Exception {
            final MOErrorException error = new InternalException(null);
            send(to, transaction, true, error.getErrorNumber(), error.getExtraInformation());
        }

        private void send(final URI to, final long transaction, final boolean isError, final Object... body)
                throws Exception {
            final MALMessage message = endpoint.createMessage(new Blob(new byte[0]), to, Time.now(),
                    InteractionType.PUBSUB, new UOctet((short) NOTIFY), transaction,
                    new UShort(TestArea.AREA), new UShort(TestArea.SERVICE), new UShort(TestArea.MONITOR),
                    new UOctet(TestArea.AREA_VERSION), isError, new NamedValueList(), null, body);
            message.getHeader().setFrom(new Identifier(from.getValue()));
            endpoint.sendMessage(message);
        }

        @Override
        public void onMessage(final MALEndpoint to, final MALMessage message) {
            received.add(message);
        }

        @Override
        public void onMessages(final MALEndpoint to, final MALMessage[] messages) {
            received.addAll(List.of(messages));
        }

        @Override
        public void onInternalError(final MALEndpoint to, final Throwable error) {
        }

        @Override
        public void onTransmitError(final MALEndpoint to, final MALMessageHeader header,
                final MOErrorException error, final Map qos) {
        }
    }
}

/* ----------------------------------------------------------------------------
 * Copyright (C) 2027      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO TCP/IP Transport Framework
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
import esa.mo.testbed.transport.LogRecorder;
import java.lang.reflect.Proxy;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.ccsds.moims.mo.mal.MALContext;
import org.ccsds.moims.mo.mal.MALContextFactory;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.MALInvokeOperation;
import org.ccsds.moims.mo.mal.MALOperation;
import org.ccsds.moims.mo.mal.MALProgressOperation;
import org.ccsds.moims.mo.mal.MALPubSubOperation;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MALSubmitOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.consumer.MALConsumer;
import org.ccsds.moims.mo.mal.consumer.MALInteractionAdapter;
import org.ccsds.moims.mo.mal.consumer.MALInteractionListener;
import org.ccsds.moims.mo.mal.provider.MALInteractionHandler;
import org.ccsds.moims.mo.mal.provider.MALProvider;
import org.ccsds.moims.mo.mal.provider.MALPublishInteractionListener;
import org.ccsds.moims.mo.mal.structures.AttributeTypeList;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.IdentifierList;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.QoSLevel;
import org.ccsds.moims.mo.mal.structures.SessionType;
import org.ccsds.moims.mo.mal.structures.Subscription;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALEncodedBody;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALErrorBody;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageBody;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.junit.After;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;

/**
 * What the log says about a received message that cannot be read: one line,
 * whatever kind of message it is, because a peer can send any number of them.
 *
 * <p>
 * The peer is a bare transport endpoint, so that it can send a message of any
 * kind with any bytes as its body. The other side is a provider with its
 * broker, or a consumer, that reads a body as the generated classes do.
 */
public class BrokenMessageLogTest {

    private static final String PROPERTY = "org.ccsds.moims.mo.mal.";
    private static final byte[] NOTHING = new byte[0];

    @Rule
    public final LogRecorder log = new LogRecorder();

    private final List<MALMessage> received = new CopyOnWriteArrayList<MALMessage>();
    private MALContext context;
    private ChainTransport peerTransport;
    private MALEndpoint peer;

    @BeforeClass
    public static void registerTestArea() throws MALException {
        TestArea.register();
        System.setProperty(PROPERTY + "transport.protocol.maltcp", TCPIPTransportFactoryImpl.class.getName());
        System.setProperty(PROPERTY + "encoding.protocol.maltcp", "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory");
    }

    @Before
    public void start() throws Exception {
        context = MALContextFactory.newFactory().createMALContext(onFreePort());
        final Map<String, String> properties = onFreePort();
        peerTransport = new ChainTransport("maltcp", new TCPIPBinding('/', true, properties), properties);
        peerTransport.init();
        peer = endpoint("peer");
    }

    @After
    public void stop() throws MALException {
        peerTransport.close();
        context.close();
    }

    @Test(timeout = 60000)
    public void aBrokenMessageToAProviderIsOneLine() throws Exception {
        final MALProvider provider = provider();
        // The broker of the provider refuses a peer that publishes, unread
        final URI broker = context.createBrokerManager().createBrokerBinding(null, "broker", "maltcp",
                new Blob(new byte[0]), new QoSLevel[]{QoSLevel.ASSURED}, new UInteger(1),
                new HashMap<Object, Object>(), new NamedValueList()).getURI();
        final Map<String, Object> lines = new TreeMap<String, Object>();
        final Map<String, Object> expected = new TreeMap<String, Object>();
        final List<String> answered = new ArrayList<String>();

        for (final Object[] kind : new Object[][]{
            {"SEND", InteractionType.SEND, null, TestArea.PING, "ping", "name"},
            {"SUBMIT", InteractionType.SUBMIT, 1, TestArea.SUBMIT, "submit", "value"},
            {"REQUEST", InteractionType.REQUEST, 1, TestArea.REQUEST, "request", "name"},
            {"INVOKE", InteractionType.INVOKE, 1, TestArea.INVOKE, "invoke", "data"},
            {"PROGRESS", InteractionType.PROGRESS, 1, TestArea.PROGRESS, "progress", "name"},
            {"REGISTER", InteractionType.PUBSUB, 1, TestArea.MONITOR, "monitor", "subscription"},
            {"PUBLISH_REGISTER", InteractionType.PUBSUB, 3, TestArea.MONITOR, "monitor", "names"},
            {"PUBLISH", InteractionType.PUBSUB, 5, TestArea.MONITOR, "monitor", "header"},
            {"DEREGISTER", InteractionType.PUBSUB, 7, TestArea.MONITOR, "monitor", "subscriptionIds"}}) {

            final InteractionType type = (InteractionType) kind[1];
            final URI to = (type == InteractionType.PUBSUB) ? broker : provider.getURI();
            expected.put((String) kind[0], 1);
            received.clear();
            lines.put((String) kind[0], log.linesAfter(() -> send(peer, to, type, (Integer) kind[2], 1L,
                    (Integer) kind[3], false, NOTHING), "TestService." + kind[4], "'" + kind[5] + "'"));
            for (final MALMessage answer : received) {
                assertEquals("The error for " + kind[0], MALHelper.INTERNAL_ERROR_NUMBER,
                        ((MALErrorBody) answer.getBody()).getErrorNumber());
                answered.add((String) kind[0]);
            }
        }
        assertEquals("The kinds of message that are answered", "[SUBMIT, REQUEST, INVOKE, PROGRESS, "
                + "REGISTER, PUBLISH_REGISTER, PUBLISH, DEREGISTER]", answered.toString());
        provider.createPublisher((MALPubSubOperation) TestArea.service()
                .getOperationByNumber(new UShort(TestArea.MONITOR)), new IdentifierList(), SessionType.LIVE,
                new Identifier("LIVE"), QoSLevel.ASSURED, new HashMap<Object, Object>(), new NamedValueList())
                .register(new IdentifierList(), new AttributeTypeList(), reader(MALPublishInteractionListener.class));
        expected.put("PUBLISH_ERROR", 1);
        lines.put("PUBLISH_ERROR", log.linesAfter(() -> send(peer, provider.getURI(), InteractionType.PUBSUB, 5, 1L,
                TestArea.MONITOR, true, NOTHING), "TestService.monitor", "'errorCode'"));
        assertEquals("The lines in the log for each kind of message", expected, lines);
    }

    @Test(timeout = 60000)
    public void aBrokenMessageToAConsumerIsOneLine() throws Exception {
        final MALConsumer consumer = consumer();
        final MALInteractionListener reader = reader(MALInteractionListener.class);
        final Object name = new Identifier("name");
        final Map<String, Object> lines = new TreeMap<String, Object>();
        final Map<String, Object> expected = new TreeMap<String, Object>();

        for (final Object[] kind : new Object[][]{
            {"SUBMIT_ERROR", TestArea.SUBMIT, 2, true, "submit", "errorCode"},
            {"REQUEST_RESPONSE", TestArea.REQUEST, 2, false, "request", "reply"},
            {"REQUEST_ERROR", TestArea.REQUEST, 2, true, "request", "errorCode"},
            {"INVOKE_ACK", TestArea.INVOKE, 2, false, "invoke", "ack"},
            {"INVOKE_ERROR", TestArea.INVOKE, 2, true, "invoke", "errorCode"},
            {"INVOKE_RESPONSE", TestArea.INVOKE, 3, false, "invoke", "response"},
            {"PROGRESS_ACK", TestArea.PROGRESS, 2, false, "progress", "ack"},
            {"PROGRESS_ERROR", TestArea.PROGRESS, 2, true, "progress", "errorCode"},
            {"PROGRESS_UPDATE", TestArea.PROGRESS, 3, false, "progress", "update"},
            {"PROGRESS_RESPONSE", TestArea.PROGRESS, 4, false, "progress", "response"},
            {"REGISTER_ERROR", TestArea.MONITOR, 2, true, "monitor", "errorCode"},
            {"NOTIFY", TestArea.MONITOR, 6, false, "monitor", "subscriptionId"},
            {"NOTIFY_ERROR", TestArea.MONITOR, 6, true, "monitor", "errorCode"}}) {

            final MALOperation operation = TestArea.service().getOperationByNumber(new UShort((Integer) kind[1]));
            final int stage = (Integer) kind[2];
            expected.put((String) kind[0], 1);
            received.clear();

            if (operation instanceof MALSubmitOperation) {
                consumer.asyncSubmit((MALSubmitOperation) operation, reader, new UInteger(1));
            } else if (operation instanceof MALRequestOperation) {
                consumer.asyncRequest((MALRequestOperation) operation, reader, name, new UInteger(1));
            } else if (operation instanceof MALInvokeOperation) {
                consumer.asyncInvoke((MALInvokeOperation) operation, reader, new Blob(NOTHING));
            } else if (operation instanceof MALProgressOperation) {
                consumer.asyncProgress((MALProgressOperation) operation, reader, name);
            } else {
                consumer.asyncRegister((MALPubSubOperation) operation,
                        new Subscription(new Identifier("subscription"), null, null, null), reader);
            }
            waitUntil(() -> !received.isEmpty());
            final MALMessageHeader request = received.get(0).getHeader();
            final URI to = new URI(request.getFrom().getValue());
            final InteractionType type = request.getInteractionType();
            // The stages before the broken one
            final int firstReply = 2;
            for (int i = firstReply; i < stage && type != InteractionType.PUBSUB; i++) {
                send(peer, to, type, i, request.getTransactionId(), (Integer) kind[1], false, new byte[]{0});
            }
            lines.put((String) kind[0], log.linesAfter(() -> send(peer, to, type, stage, request.getTransactionId(),
                    (Integer) kind[1], (Boolean) kind[3], NOTHING), "TestService." + kind[4], "'" + kind[5] + "'"));
        }
        assertEquals("The lines in the log for each kind of message", expected, lines);
    }

    @Test(timeout = 60000)
    public void aBrokenErrorOfAnUnknownOperationIsOneLine() throws Exception {
        final List<String> told = new CopyOnWriteArrayList<String>();
        consumer().asyncRequest((MALRequestOperation) TestArea.service()
                .getOperationByNumber(new UShort(TestArea.REQUEST)), new MALInteractionAdapter() {
            @Override
            public void requestErrorReceived(final MALMessageHeader header, final MALErrorBody body,
                    final Map qosProperties) throws MALException {
                try {
                    told.add("error " + body.getErrorNumber());
                } catch (MALException ex) {
                    told.add("exception");
                    throw ex;
                }
            }
        }, new Identifier("name"), new UInteger(1));
        waitUntil(() -> !received.isEmpty());
        final MALMessageHeader request = received.get(0).getHeader();
        final int unknown = 99;

        assertEquals("The lines in the log", 1, log.linesAfter(() -> send(peer,
                new URI(request.getFrom().getValue()), InteractionType.REQUEST, 2, request.getTransactionId(),
                unknown, true, NOTHING), "99", "'errorCode'"));
        assertEquals("What the consumer was told", "[exception]", told.toString());
    }

    /**
     * The encodings do not always throw a MALException, for example for a Blob
     * with a length below zero. The sender gets the same error in all cases,
     * without the stack trace.
     */
    @Test(timeout = 60000)
    public void theSenderGetsAnErrorWhateverTheBytesAre() throws Exception {
        final URI to = provider().getURI();
        final byte[] aTextWithoutItsEnd = {1, 0, 0, 0, 9, 'a'};
        final byte[] aTextWithALengthBelowZero = {1, -128, 0, 0, 0};
        final byte[] aBlobWithALengthBelowZero = {1, -1, -1, -1, -1, -1, -1, -1, -1};

        for (final Object[] broken : new Object[][]{
            {InteractionType.REQUEST, TestArea.REQUEST, aTextWithoutItsEnd, "'name'"},
            {InteractionType.REQUEST, TestArea.REQUEST, aTextWithALengthBelowZero, "'name'"},
            {InteractionType.INVOKE, TestArea.INVOKE, aBlobWithALengthBelowZero, "'data'"}}) {
            final byte[] body = (byte[]) broken[2];
            final String bytes = Arrays.toString(body);
            received.clear();
            assertEquals("The lines in the log for " + bytes, 1, log.linesAfter(() -> send(peer, to,
                    (InteractionType) broken[0], 1, 1L, (Integer) broken[1], false, body), (String) broken[3]));
            waitUntil(() -> !received.isEmpty());
            final MALErrorBody error = (MALErrorBody) received.get(0).getBody();
            assertEquals("The error for " + bytes, MALHelper.INTERNAL_ERROR_NUMBER, error.getErrorNumber());
            final String text = String.valueOf(error.getExtraInformation());
            assertTrue("The text for " + bytes + ": " + text, !text.contains("\tat "));
        }
    }

    @Test(timeout = 60000)
    public void theReaderOfABrokenReplyGetsTheException() throws Exception {
        final MALConsumer consumer = consumer();
        final Thread replier = new Thread(() -> {
            try {
                waitUntil(() -> !received.isEmpty());
                final MALMessageHeader request = received.get(0).getHeader();
                send(peer, new URI(request.getFrom().getValue()), InteractionType.REQUEST, 2,
                        request.getTransactionId(), TestArea.REQUEST, false, NOTHING);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
        replier.start();
        final MALMessageBody reply = consumer.request((MALRequestOperation) TestArea.service()
                .getOperationByNumber(new UShort(TestArea.REQUEST)), new Identifier("name"), new UInteger(1));

        assertEquals("The lines in the log", 1, log.linesAfter(() -> {
            try {
                reply.getBodyElement(0, null);
                throw new AssertionError("The broken reply was read");
            } catch (MALException ex) {
                // The application is told
            }
        }, "TestService.request", "'reply'"));
    }

    @Test(timeout = 60000)
    public void theSenderCannotAddLinesToTheLog() throws Exception {
        final StringBuilder name = new StringBuilder("peer\nWARNING: a line of its own\r\n\u2028\u0085");
        while (name.length() < 20_000) {
            name.append("a very long name ");
        }
        final MALEndpoint sender = endpoint(name.toString());
        final URI to = provider().getURI();

        assertEquals("The lines in the log", 1, log.linesAfter(() -> send(sender, to, InteractionType.SEND, null, 1L,
                TestArea.PING, false, NOTHING), "TestService.ping", "'name'"));
        final int length = log.lastMessage().length();
        assertTrue("The line has " + length + " characters", length < 600);
    }

    // ------------------------------------------------------------ helpers

    private interface Condition {

        boolean holds();
    }

    private static void waitUntil(final Condition condition) throws InterruptedException {
        final long deadline = System.nanoTime() + 10_000_000_000L;
        while (!condition.holds()) {
            assertTrue("It did not happen in time", System.nanoTime() < deadline);
            Thread.sleep(10);
        }
    }

    private static void send(final MALEndpoint from, final URI to, final InteractionType type,
            final Integer stage, final Long transactionId, final int operation,
            final boolean isError, final byte[] body) throws Exception {
        from.sendMessage(from.createMessage(new Blob(), to, new Time(System.currentTimeMillis()), type,
                (stage == null) ? null : new UOctet(stage.shortValue()), transactionId,
                new UShort(TestArea.AREA), new UShort(TestArea.SERVICE), new UShort(operation),
                new UOctet(TestArea.AREA_VERSION), isError, new NamedValueList(), null,
                new MALEncodedBody(new Blob(body))));
    }

    /**
     * @return A provider with its own broker, which reads the first field of
     * each body, as the generated classes do.
     */
    private MALProvider provider() throws MALException {
        final MALInteractionHandler handler = (MALInteractionHandler) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{MALInteractionHandler.class}, (proxy, method, arguments) -> {
                    if (method.getName().startsWith("handle")) {
                        ((MALMessageBody) arguments[1]).getBodyElement(0, null);
                    }
                    return null;
                });
        return context.createProviderManager().createProvider("provider", "maltcp", TestArea.service(),
                new Blob(new byte[0]), handler, new QoSLevel[]{QoSLevel.ASSURED}, new UInteger(1), null, true,
                null, new NamedValueList());
    }

    /**
     * @return A consumer of the peer.
     */
    private MALConsumer consumer() throws MALException {
        return context.createConsumerManager().createConsumer("consumer", peer.getURI(), peer.getURI(),
                TestArea.service(), new Blob(new byte[0]), new IdentifierList(), new Identifier("network"),
                SessionType.LIVE, new Identifier("LIVE"), QoSLevel.ASSURED, new HashMap<Object, Object>(),
                new UInteger(0), new NamedValueList());
    }

    /**
     * @param listener The type of the listener.
     * @return A listener that reads the first field of each body, as the
     * generated adapters do.
     */
    private static <T> T reader(final Class<T> listener) {
        return listener.cast(Proxy.newProxyInstance(listener.getClassLoader(),
                new Class<?>[]{listener}, (proxy, method, arguments) -> {
                    for (final Object argument : (arguments == null) ? new Object[0] : arguments) {
                        if (argument instanceof MALErrorBody) {
                            ((MALErrorBody) argument).getError();
                        } else if (argument instanceof MALMessageBody) {
                            ((MALMessageBody) argument).getBodyElement(0, null);
                        }
                    }
                    return null;
                }));
    }

    private MALEndpoint endpoint(final String name) throws MALException {
        final MALEndpoint endpoint = peerTransport.createEndpoint(name, null, null);
        endpoint.setMessageListener(new MALMessageListener() {
            @Override
            public void onMessage(final MALEndpoint to, final MALMessage message) {
                received.add(message);
            }

            @Override
            public void onMessages(final MALEndpoint to, final MALMessage[] messages) {
                for (final MALMessage message : messages) {
                    received.add(message);
                }
            }

            @Override
            public void onInternalError(final MALEndpoint to, final Throwable error) {
            }

            @Override
            public void onTransmitError(final MALEndpoint to, final MALMessageHeader header,
                    final MOErrorException error, final Map qos) {
            }
        });
        endpoint.startMessageDelivery();
        return endpoint;
    }

    private static Map<String, String> onFreePort() throws Exception {
        final Map<String, String> properties = new HashMap<String, String>();
        try (ServerSocket probe = new ServerSocket(0)) {
            properties.put(PROPERTY + "transport.tcpip.host", "127.0.0.1");
            properties.put(PROPERTY + "transport.tcpip.port", Integer.toString(probe.getLocalPort()));
            properties.put(PROPERTY + "transport.default.protocol", "maltcp://");
        }
        return properties;
    }
}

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
package esa.mo.mal.transport.http.test;

import esa.mo.mal.impl.transport.ChainTransport;
import esa.mo.mal.transport.http.HTTPBinding;
import esa.mo.mal.transport.http.HTTPTransportFactoryImpl;
import java.lang.reflect.Proxy;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALContext;
import org.ccsds.moims.mo.mal.MALContextFactory;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.provider.MALInteractionHandler;
import org.ccsds.moims.mo.mal.provider.MALProvider;
import org.ccsds.moims.mo.mal.provider.MALRequest;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.QoSLevel;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageBody;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.junit.After;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * A provider answers each request in the HTTP response to that request, also
 * when another peer has a request open with the same transaction identifier and
 * states the same addresses: the peers choose all of them.
 */
public class HTTPReplyExchangeTest {

    private static final String PROPERTY = "org.ccsds.moims.mo.mal.";
    private static final String FIXED_BINARY = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";
    private static final long TRANSACTION = 7;
    private static final int MAXIMUM = 20000;

    /**
     * Ends the wait of the provider, which keeps the first request open.
     */
    private final CountDownLatch answer = new CountDownLatch(1);
    private final List<String> handled = new CopyOnWriteArrayList<>();
    private MALContext context;
    private MALProvider provider;
    private Peer consumer;
    private Peer other;

    @BeforeClass
    public static void registerTestArea() throws MALException {
        TestArea.register();
        System.setProperty(PROPERTY + "transport.protocol.malhttp", HTTPTransportFactoryImpl.class.getName());
        System.setProperty(PROPERTY + "encoding.protocol.malhttp", FIXED_BINARY);
    }

    @Before
    public void start() throws Exception {
        final Map<String, String> properties = properties();
        properties.put(PROPERTY + "transport.http.maxmessagebytes", Integer.toString(MAXIMUM));
        context = MALContextFactory.newFactory().createMALContext(properties);
        provider = provider();
        consumer = new Peer();
        other = new Peer();
    }

    @After
    public void stop() throws MALException {
        answer.countDown();
        consumer.transport.close();
        other.transport.close();
        context.close();
    }

    @Test(timeout = 60000)
    public void theSameTransactionOfTwoPeersIsAnsweredToEach() throws Exception {
        bothAreAnswered();
    }

    @Test(timeout = 60000)
    public void aPeerThatStatesTheAddressOfAnotherDoesNotGetItsReply() throws Exception {
        other.from = consumer.from;
        bothAreAnswered();
    }

    private void bothAreAnswered() throws Exception {
        consumer.request("consumer");
        waitUntil("The request did not arrive", () -> handled.contains("consumer"));
        other.request("other");
        letItArrive();
        answer.countDown();

        waitUntil("The consumer got no reply", () -> !consumer.received.isEmpty());
        waitUntil("The other peer got no reply", () -> !other.received.isEmpty());
        assertEquals("[reply to consumer]", consumer.received.toString());
        assertEquals("[reply to other]", other.received.toString());
    }

    /**
     * The reply does not go to the local endpoint that has the stated address.
     */
    @Test(timeout = 60000)
    public void aPeerThatStatesALocalAddressGetsItsReply() throws Exception {
        answer.countDown();
        other.from = provider.getURI().getValue();
        other.request("other");

        waitUntil("The peer got no reply", () -> !other.received.isEmpty());
        assertEquals("[reply to other]", other.received.toString());
    }

    @Test(timeout = 60000)
    public void aRefusedMessageDoesNotTakeTheReplyOfAnother() throws Exception {
        anErrorOfTheTransportDoesNotTakeTheReplyOfAnother("2", new byte[2 * MAXIMUM]);
    }

    @Test(timeout = 60000)
    public void anUnknownEncodingDoesNotTakeTheReplyOfAnother() throws Exception {
        anErrorOfTheTransportDoesNotTakeTheReplyOfAnother("99", new byte[10]);
    }

    @Test(timeout = 60000)
    public void aMessageToAnUnknownEndpointIsAnswered() throws Exception {
        final HttpResponse<byte[]> error = post("-unknown", "2", new byte[0]).get(10, TimeUnit.SECONDS);
        assertEquals("true", error.headers().firstValue("X-MAL-Is-Error-Message").orElse("none"));
    }

    private void anErrorOfTheTransportDoesNotTakeTheReplyOfAnother(final String encoding,
            final byte[] body) throws Exception {
        consumer.request("consumer");
        waitUntil("The request did not arrive", () -> handled.contains("consumer"));

        // While the request of the consumer is open
        final HttpResponse<byte[]> error = post("", encoding, body).get(10, TimeUnit.SECONDS);
        assertEquals("true", error.headers().firstValue("X-MAL-Is-Error-Message").orElse("none"));
        assertEquals("What the consumer got", "[]", consumer.received.toString());

        answer.countDown();
        waitUntil("The consumer got no reply", () -> !consumer.received.isEmpty());
        assertEquals("[reply to consumer]", consumer.received.toString());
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

    /**
     * Waits for a request that the provider cannot handle yet, because it still
     * handles the one before with the same transaction.
     */
    private static void letItArrive() throws InterruptedException {
        Thread.sleep(500);
    }

    private static Map<String, String> properties() throws Exception {
        final Map<String, String> properties = new HashMap<>();
        try (ServerSocket probe = new ServerSocket(0)) {
            properties.put(PROPERTY + "transport.http.host", "127.0.0.1");
            properties.put(PROPERTY + "transport.http.port", Integer.toString(probe.getLocalPort()));
        }
        return properties;
    }

    /**
     * Sends a request with the addresses and the transaction of the consumer.
     */
    private CompletableFuture<HttpResponse<byte[]>> post(final String suffix, final String encoding,
            final byte[] body) {
        final HttpRequest request = HttpRequest.newBuilder(
                URI.create(provider.getURI().getValue().replace("malhttp://", "http://") + suffix))
                .header("Content-Type", "application/mal")
                .header("X-MAL-Encoding", encoding)
                .header("X-MAL-Authentication-Id", "")
                .header("X-MAL-From", consumer.from)
                .header("X-MAL-Version-Number", "1")
                .header("X-MAL-Interaction-Type", "REQUEST")
                .header("X-MAL-Interaction-Stage", "1")
                .header("X-MAL-Transaction-Id", Long.toString(TRANSACTION))
                .header("X-MAL-Service-Area", Integer.toString(TestArea.AREA))
                .header("X-MAL-Service", Integer.toString(TestArea.SERVICE))
                .header("X-MAL-Operation", Integer.toString(TestArea.REQUEST))
                .header("X-MAL-Area-Version", Integer.toString(TestArea.AREA_VERSION))
                .header("X-MAL-Is-Error-Message", "False")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
                .sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    /**
     * @return A provider that names the sender of a request in its reply.
     */
    private MALProvider provider() throws MALException {
        final MALInteractionHandler handler = (MALInteractionHandler) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{MALInteractionHandler.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("handleRequest")) {
                        final String sender = ((MALMessageBody) arguments[1])
                                .getBodyElement(0, new Identifier()).toString();
                        handled.add(sender);
                        answer.await();
                        ((MALRequest) arguments[0]).sendResponse(new Identifier("reply to " + sender));
                    }
                    return null;
                });
        return context.createProviderManager().createProvider("provider", "malhttp", TestArea.service(),
                new Blob(new byte[0]), handler, new QoSLevel[]{QoSLevel.ASSURED}, new UInteger(1), null, false,
                null, new NamedValueList());
    }

    /**
     * A client, as a bare transport endpoint, which keeps the replies that it
     * receives. It can state the address of another one as its own.
     */
    private final class Peer implements MALMessageListener {

        private final List<String> received = new CopyOnWriteArrayList<>();
        private final ChainTransport transport;
        private final MALEndpoint endpoint;
        private String from;

        Peer() throws Exception {
            final Map<String, String> properties = properties();
            transport = new ChainTransport("malhttp", new HTTPBinding('/', true, properties), properties);
            transport.init();
            // The name of the provider, so that it also gets the replies to a
            // request that states the address of the provider
            endpoint = transport.createEndpoint("provider", null, null);
            endpoint.setMessageListener(this);
            endpoint.startMessageDelivery();
            from = endpoint.getURI().getValue();
        }

        void request(final String name) throws Exception {
            final MALMessage message = endpoint.createMessage(new Blob(new byte[0]), provider.getURI(), Time.now(),
                    InteractionType.REQUEST, new UOctet((short) 1), TRANSACTION, new UShort(TestArea.AREA),
                    new UShort(TestArea.SERVICE), new UShort(TestArea.REQUEST), new UOctet(TestArea.AREA_VERSION),
                    false, new NamedValueList(), null, new Identifier(name), new UInteger(1));
            message.getHeader().setFrom(new Identifier(from));
            endpoint.sendMessage(message);
        }

        @Override
        public void onMessage(final MALEndpoint to, final MALMessage message) {
            try {
                received.add(message.getHeader().getIsErrorMessage() ? "error"
                        : message.getBody().getBodyElement(0, new Identifier()).toString());
            } catch (MALException ex) {
                received.add(ex.toString());
            }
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

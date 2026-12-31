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
package esa.mo.mal.transport.http.test;

import esa.mo.mal.impl.transport.ChainTransport;
import esa.mo.mal.transport.http.HTTPBinding;
import esa.mo.mal.transport.http.api.IPostClient;
import esa.mo.mal.transport.http.api.jetty.JettyClient;
import esa.mo.mal.transport.http.api.jetty.JettyServer;
import esa.mo.mal.transport.http.connection.JdkClient;
import esa.mo.mal.transport.http.connection.JdkServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MALSendOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Closing the HTTP transport ends its threads. A thread that stays keeps the
 * Java process of the application alive, unless it is a daemon thread. What was
 * sent before that still arrives.
 */
public class HTTPCloseTest {

    private static final String PREFIX = "org.ccsds.moims.mo.mal.transport.http.";
    private static final String[] MODES = {"RequestResponse", "NoResponse", "NoEncoding"};
    private static final Class<?>[] CLIENTS = {JdkClient.class, JettyClient.class};
    private static final Class<?>[] SERVERS = {JdkServer.class, JettyServer.class};

    @BeforeClass
    public static void setUpClass() throws Exception {
        TestArea.register();
        System.setProperty("org.ccsds.moims.mo.mal.encoding.protocol.malhttp",
                "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory");
    }

    /**
     * Nobody gets the reply any more, so the request ends at once.
     */
    @Test(timeout = 60000)
    public void aRequestThatWaitsForItsReplyEnds() throws Exception {
        for (final Class<?> client : CLIENTS) {
            final Set<Thread> before = Thread.getAllStackTraces().keySet();
            try (ServerSocket silentProvider = provider()) {
                final ChainTransport consumer = transport("RequestResponse", client, JdkServer.class);
                request(consumer, addressOf(silentProvider));
                close(consumer).get(3, TimeUnit.SECONDS);
                assertTheProcessCanEnd(client, before);
            }
        }
    }

    /**
     * The client of the JDK cannot be shut down while it reads a reply. That
     * neither blocks the closing nor keeps the process alive.
     */
    @Test(timeout = 60000)
    public void aReplyThatStopsInTheMiddleIsGivenUp() throws Exception {
        for (final Class<?> client : CLIENTS) {
            final Set<Thread> before = Thread.getAllStackTraces().keySet();
            try (ServerSocket provider = provider()) {
                final ChainTransport consumer = transport("RequestResponse", client, JdkServer.class);
                request(consumer, addressOf(provider));
                try (Socket connection = provider.accept()) {
                    assertTrue(staysOpen(connection, 300));
                    connection.getOutputStream().write(("HTTP/1.1 200 OK\r\n"
                            + HTTPFailedExchangeTest.REPLY_HEADERS
                            + "Content-Length: 100\r\n\r\nhalf").getBytes(StandardCharsets.US_ASCII));
                    Thread.sleep(300);
                    close(consumer).get(10, TimeUnit.SECONDS);
                    assertTheProcessCanEnd(client, before);
                }
            }
        }
    }

    /**
     * The client of the JDK can connect again when it is shut down in the moment
     * in which another thread starts to wait for the response.
     */
    @Test(timeout = 60000)
    public void aClientThatWasShutDownDoesNotWait() throws Exception {
        for (final Class<?> type : CLIENTS) {
            try (ServerSocket silentProvider = provider()) {
                for (int i = 0; i < 100; i++) {
                    final IPostClient client
                            = (IPostClient) type.getDeclaredConstructor().newInstance();
                    client.initAndConnectClient("http://127.0.0.1:"
                            + silentProvider.getLocalPort() + "/", false, null, null);
                    client.writeFullRequestBody(new byte[]{1});
                    client.sendRequest();
                    final Thread waiting = new Thread(() -> {
                        try {
                            client.getStatusCode();
                        } catch (Exception ex) {
                            // As expected: the client was shut down
                        }
                    });
                    waiting.start();
                    client.shutDown();
                    waiting.join(3000);
                    assertFalse(type.getSimpleName(), waiting.isAlive());
                    silentProvider.accept().close();
                }
            }
        }
    }

    /**
     * A provider answers each message, also when the message has no reply. Here
     * it does not, and it does not even read the long message.
     */
    @Test(timeout = 60000)
    public void aMessageWithoutAnAnswerEnds() throws Exception {
        final Set<Thread> before = Thread.getAllStackTraces().keySet();
        try (ServerSocket silentProvider = provider()) {
            final List<ChainTransport> consumers = new ArrayList<>();
            for (final Class<?> client : CLIENTS) {
                for (final String mode : MODES) {
                    consumers.add(transport(mode, client, JdkServer.class));
                    ping(consumers.get(consumers.size() - 1), addressOf(silentProvider), "short");
                }
                consumers.add(transport("NoEncoding", client, JdkServer.class));
                try {
                    ping(consumers.get(consumers.size() - 1), addressOf(silentProvider),
                            "x".repeat(20000000));
                    fail("The message was sent");
                } catch (MALTransmitErrorException ex) {
                    // As expected: it is still being sent
                }
            }
            // At the same time, because each one waits some seconds for the answer
            CompletableFuture.allOf(consumers.stream().map(HTTPCloseTest::close)
                    .toArray(CompletableFuture[]::new)).join();
            assertTheProcessCanEnd(HTTPBinding.class, before);
            for (int i = 0; i < consumers.size(); i++) {
                try (Socket connection = silentProvider.accept()) {
                    assertFalse(staysOpen(connection, 5000));
                }
            }
        }
    }

    /**
     * A provider delivers a message after it has answered. So a message that was
     * sent just before the transport is closed gets the time for that.
     */
    @Test(timeout = 60000)
    public void theAnswerToAMessageIsAwaited() throws Exception {
        for (final Class<?> client : CLIENTS) {
            for (final String mode : MODES) {
                try (ServerSocket slowProvider = provider()) {
                    final ChainTransport consumer = transport(mode, client, JdkServer.class);
                    ping(consumer, addressOf(slowProvider), "short");
                    final CompletableFuture<Void> closed = close(consumer);
                    try (Socket connection = slowProvider.accept()) {
                        assertTrue(client + " in the mode " + mode, staysOpen(connection, 300));
                        connection.getOutputStream().write("HTTP/1.1 204 No Content\r\n\r\n"
                                .getBytes(StandardCharsets.US_ASCII));
                        closed.get(2, TimeUnit.SECONDS);
                    }
                }
            }
        }
    }

    @Test(timeout = 60000)
    public void theThreadsOfTheServerEnd() throws Exception {
        for (final Class<?> server : SERVERS) {
            final Set<Thread> before = Thread.getAllStackTraces().keySet();
            final ChainTransport provider = transport("NoEncoding", JdkClient.class, server);
            final ChainTransport consumer = transport("NoEncoding", JdkClient.class, server);
            final Listener received = new Listener();
            ping(consumer, endpoint(provider, received).getURI().getValue(), "short");
            received.next();
            consumer.close();
            provider.close();
            assertTheProcessCanEnd(server, before);
        }
    }

    /**
     * The second reply waits in the queue when the provider closes, because the
     * consumer does not read the first one before that.
     */
    @Test(timeout = 60000)
    public void aReplyInTheQueueIsStillSent() throws Exception {
        for (final Class<?> server : SERVERS) {
            final ChainTransport provider = transport("RequestResponse", JdkClient.class, server);
            final Listener received = new Listener();
            final MALEndpoint endpoint = endpoint(provider, received);
            final IPostClient first = post(endpoint, 1);
            reply(endpoint, received.next(), "x".repeat(20000000));
            assertEquals(200, first.getStatusCode());
            final IPostClient second = post(endpoint, 2);
            reply(endpoint, received.next(), "short");
            Thread.sleep(200);
            final CompletableFuture<Void> closed = close(provider);
            Thread.sleep(200);
            assertTrue(first.readFullResponseBody().length > 20000000);
            assertEquals(server.getSimpleName(), 200, second.getStatusCode());
            closed.get(3, TimeUnit.SECONDS);
        }
    }

    /**
     * Fails if a thread that was started since then keeps the process alive.
     */
    private static void assertTheProcessCanEnd(final Class<?> tested, final Set<Thread> before)
            throws InterruptedException {
        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        List<String> threads;
        do {
            Thread.sleep(20);
            threads = Thread.getAllStackTraces().keySet().stream()
                    .filter(thread -> !thread.isDaemon() && !before.contains(thread))
                    .map(Thread::getName).collect(Collectors.toList());
        } while (!threads.isEmpty() && System.nanoTime() < end);
        assertEquals(tested.getSimpleName(), Collections.emptyList(), threads);
    }

    /**
     * Reads what a client sends, and returns whether the connection is still open
     * some milliseconds after that.
     */
    private static boolean staysOpen(final Socket connection, final int millis)
            throws IOException {
        connection.setSoTimeout(millis);
        try {
            connection.getInputStream().transferTo(OutputStream.nullOutputStream());
            return false;
        } catch (SocketTimeoutException ex) {
            return true;
        }
    }

    /** A provider that accepts connections, but does nothing by itself. */
    private static ServerSocket provider() throws IOException {
        return new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
    }

    private static String addressOf(final ServerSocket provider) {
        return "malhttp://127.0.0.1:" + provider.getLocalPort() + "/provider";
    }

    private static MALEndpoint endpoint(final ChainTransport provider, final Listener listener)
            throws MALException {
        final MALEndpoint endpoint = provider.createEndpoint("provider", null, null);
        endpoint.setMessageListener(listener);
        endpoint.startMessageDelivery();
        return endpoint;
    }

    private static CompletableFuture<Void> close(final ChainTransport transport) {
        return CompletableFuture.runAsync(() -> {
            try {
                transport.close();
            } catch (MALException ex) {
                throw new IllegalStateException(ex);
            }
        }, task -> new Thread(task, "closing").start());
    }

    /** Sends a request to the provider, without reading the response. */
    private static IPostClient post(final MALEndpoint provider, final int transaction)
            throws Exception {
        final IPostClient client = new JdkClient();
        client.initAndConnectClient(provider.getURI().getValue().replace("malhttp:", "http:"),
                false, null, null);
        client.setRequestHeader("X-MAL-From", "malhttp://127.0.0.1:1/consumer");
        client.setRequestHeader("X-MAL-Version-Number", "1");
        client.setRequestHeader("X-MAL-Interaction-Type", "REQUEST");
        client.setRequestHeader("X-MAL-Interaction-Stage", "1");
        client.setRequestHeader("X-MAL-Transaction-Id", Integer.toString(transaction));
        client.setRequestHeader("X-MAL-Service-Area", Integer.toString(TestArea.AREA));
        client.setRequestHeader("X-MAL-Service", Integer.toString(TestArea.SERVICE));
        client.setRequestHeader("X-MAL-Operation", Integer.toString(TestArea.REQUEST));
        client.setRequestHeader("X-MAL-Area-Version", Integer.toString(TestArea.AREA_VERSION));
        client.setRequestHeader("X-MAL-Is-Error-Message", "False");
        client.writeFullRequestBody(new byte[1]);
        client.sendRequest();
        return client;
    }

    /** Replies in a thread of its own, because that takes until the reply is sent. */
    private static void reply(final MALEndpoint provider, final MALMessage request,
            final String text) {
        final MALMessageHeader header = request.getHeader();
        new Thread(() -> {
            try {
                provider.sendMessage(provider.createMessage(new Blob(new byte[0]),
                        header.getFromURI(), Time.now(), InteractionType.REQUEST,
                        MALRequestOperation.REQUEST_RESPONSE_STAGE, header.getTransactionId(),
                        header.getServiceArea(), header.getService(), header.getOperation(),
                        header.getAreaVersion(), false, new NamedValueList(), null,
                        new Identifier(text)));
            } catch (MALTransmitErrorException ex) {
                // The test looks at what the consumer gets
            } catch (MALException ex) {
                throw new IllegalStateException(ex);
            }
        }, "replying").start();
    }

    private static void request(final ChainTransport from, final String to) throws Exception {
        send(from, to, InteractionType.REQUEST, MALRequestOperation.REQUEST_STAGE,
                TestArea.REQUEST, new Identifier("name"), new UInteger(1));
    }

    private static void ping(final ChainTransport from, final String to, final String text)
            throws Exception {
        send(from, to, InteractionType.SEND, MALSendOperation.SEND_STAGE,
                TestArea.PING, new Identifier(text));
    }

    private static void send(final ChainTransport from, final String to,
            final InteractionType type, final UOctet stage, final int operation,
            final Object... body) throws Exception {
        final MALEndpoint endpoint = from.createEndpoint("consumer", null, null);
        endpoint.sendMessage(endpoint.createMessage(new Blob(new byte[0]), new URI(to),
                Time.now(), type, stage, 1L, new UShort(TestArea.AREA),
                new UShort(TestArea.SERVICE), new UShort(operation),
                new UOctet((short) TestArea.AREA_VERSION), false, new NamedValueList(), null, body));
    }

    private static ChainTransport transport(final String mode, final Class<?> client,
            final Class<?> server) throws MALException {
        final Map<String, String> properties = new HashMap<>();
        properties.put(PREFIX + "host", "127.0.0.1");
        properties.put(PREFIX + "bindingmode", mode);
        properties.put(PREFIX + "clientimpl", client.getName());
        properties.put(PREFIX + "serverimpl", server.getName());
        properties.put(PREFIX + "timeout", "1");
        // So that the queue takes a message while it sends a long one
        properties.put(PREFIX + "egressbytes", "100000000");
        final ChainTransport transport = new ChainTransport("malhttp",
                new HTTPBinding('/', false, properties), properties);
        transport.init();
        return transport;
    }

    private static final class Listener implements MALMessageListener {

        private final BlockingQueue<MALMessage> received = new LinkedBlockingQueue<>();

        MALMessage next() throws InterruptedException {
            final MALMessage message = received.poll(10, TimeUnit.SECONDS);
            assertNotNull("No message arrived", message);
            return message;
        }

        @Override
        public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
            received.add(message);
        }

        @Override
        public void onMessages(final MALEndpoint endpoint, final MALMessage[] messages) {
            Collections.addAll(received, messages);
        }

        @Override
        public void onInternalError(final MALEndpoint endpoint, final Throwable cause) {
            // Not expected
        }

        @Override
        public void onTransmitError(final MALEndpoint endpoint, final MALMessageHeader header,
                final MOErrorException error, final Map qosMap) {
            // Not expected
        }
    }
}

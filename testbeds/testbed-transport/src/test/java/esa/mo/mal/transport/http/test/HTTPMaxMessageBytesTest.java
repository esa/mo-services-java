/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO HTTP Transport Framework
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
import esa.mo.mal.transport.http.util.BodyTooLargeException;
import esa.mo.mal.transport.http.util.HttpCompression;
import esa.mo.testbed.transport.AllocatedMemory;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.SimpleFormatter;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALErrorBody;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;
import org.junit.After;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests what the maximum message size means over HTTP, where each message has
 * its own exchange: the consumer of a request or a reply that is refused gets an
 * error at once, and a refused request is answered with the status 413. Without
 * a maximum, long replies arrive with either client.
 */
public class HTTPMaxMessageBytesTest {

    private static final String PREFIX = "org.ccsds.moims.mo.mal.transport.http.";
    private static final String ENCODING_PROPERTY
            = "org.ccsds.moims.mo.mal.encoding.protocol.malhttp";
    private static final String FIXED_BINARY
            = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";
    private static final String JETTY = "jetty";
    private static final String JDK = "jdk";
    private static final int MAXIMUM = 20000;
    private static final int BEYOND = 30000;
    /** Long enough that a server cannot answer before all of it was sent. */
    private static final int FAR_BEYOND = 20000000;
    private static final String DELIVERY_FAILED
            = "error " + MALHelper.DELIVERY_FAILED_ERROR_NUMBER;

    private final List<ChainTransport> transports = new ArrayList<>();
    private long transaction = 0;

    @BeforeClass
    public static void setUpClass() throws Exception {
        TestArea.register();
        System.setProperty(ENCODING_PROPERTY, FIXED_BINARY);
    }

    @After
    public void tearDown() throws MALException {
        for (final ChainTransport transport : transports) {
            transport.close();
        }
    }

    @Test(timeout = 120000)
    public void aLongerRequestIsAnsweredWithAnError() throws Exception {
        for (final String impl : new String[]{JDK, JETTY}) {
            for (final String mode : new String[]{"RequestResponse", "NoResponse"}) {
                for (final String compression : new String[]{"none", "gzip"}) {
                    final String label = impl + ", " + mode + ", " + compression;
                    final ChainTransport provider = transport(impl, mode, compression, MAXIMUM);
                    final Consumer consumer = new Consumer(transport(impl, mode, compression, 0));
                    // The error has to come from the endpoint of the request
                    for (final String name : new String[]{"one", "two", "three"}) {
                        answering(provider, name);
                    }
                    for (final String name : new String[]{"one", "two", "three"}) {
                        final MALEndpoint endpoint = provider.getEndpoint(name);
                        assertEquals(label + ", " + name, DELIVERY_FAILED,
                                consumer.request(endpoint, BEYOND, 10));
                        assertEquals(label + ", " + name, DELIVERY_FAILED,
                                consumer.request(endpoint, FAR_BEYOND, 10));
                        assertEquals(label + ", " + name, "reply of 10",
                                consumer.request(endpoint, 10, 10));
                    }
                }
            }
        }
    }

    @Test(timeout = 120000)
    public void aLongerReplyEndsTheInteractionWithAnError() throws Exception {
        for (final String impl : new String[]{JDK, JETTY}) {
            for (final String mode : new String[]{"RequestResponse", "NoResponse"}) {
                for (final String compression : new String[]{"none", "gzip"}) {
                    final String label = impl + ", " + mode + ", " + compression;
                    final MALEndpoint provider = answering(
                            transport(impl, mode, compression, 0), "provider");
                    final Consumer consumer = new Consumer(
                            transport(impl, mode, compression, MAXIMUM));
                    assertEquals(label, DELIVERY_FAILED, consumer.request(provider, 10, BEYOND));
                    assertEquals(label, "reply of 10", consumer.request(provider, 10, 10));
                }
            }
        }
    }

    @Test(timeout = 60000)
    public void aRefusedRequestGetsTheStatus413() throws Exception {
        for (final String impl : new String[]{JDK, JETTY}) {
            for (final String mode : new String[]{"RequestResponse", "NoResponse", "NoEncoding"}) {
                final ChainTransport provider = transport(impl, mode, "none", MAXIMUM);
                final MALEndpoint endpoint = answering(provider, "provider");
                final HttpRequest request = HttpRequest.newBuilder(new URI(
                        endpoint.getURI().getValue().replace("malhttp:", "http:")))
                        .header("X-MAL-From", "malhttp://127.0.0.1:1/consumer")
                        .header("X-MAL-Version-Number", "1")
                        .header("X-MAL-Interaction-Type", "SEND")
                        .header("X-MAL-Transaction-Id", "1")
                        .header("X-MAL-Service-Area", Integer.toString(TestArea.AREA))
                        .header("X-MAL-Service", Integer.toString(TestArea.SERVICE))
                        .header("X-MAL-Operation", Integer.toString(TestArea.PING))
                        .header("X-MAL-Area-Version", Integer.toString(TestArea.AREA_VERSION))
                        .header("X-MAL-Is-Error-Message", "False")
                        // Long enough that the server cannot have received all
                        // of it when it reads the headers
                        .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[20000000]))
                        .build();
                assertEquals(impl + ", " + mode, 413, HttpClient.newHttpClient()
                        .send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
            }
        }
    }

    /**
     * Without the MAL header no error can be returned: the sender logs it.
     */
    @Test(timeout = 60000)
    public void theSenderLogsARefusalWithoutTheMALHeader() throws Exception {
        for (final String impl : new String[]{JDK, JETTY}) {
            final MALEndpoint provider = answering(
                    transport(impl, "NoEncoding", "none", MAXIMUM), "provider");
            final Consumer consumer = new Consumer(transport(impl, "NoEncoding", "none", 0));
            final BlockingQueue<String> logged = new LinkedBlockingQueue<>();
            final Handler handler = new Handler() {
                @Override
                public void publish(final LogRecord entry) {
                    final String text = new SimpleFormatter().formatMessage(entry);
                    if (text.contains(provider.getURI().getValue())) {
                        logged.add(text);
                    }
                }

                @Override
                public void flush() {
                }

                @Override
                public void close() {
                }
            };
            HTTPBinding.RLOGGER.addHandler(handler);
            try {
                consumer.send(provider, BEYOND, 10);
                final String text = logged.poll(5, TimeUnit.SECONDS);
                assertNotNull(impl + ": nothing was logged", text);
                assertTrue(impl + ": " + text, text.contains("413"));
                assertEquals(impl, "reply of 10", consumer.request(provider, 10, 10));
            } finally {
                HTTPBinding.RLOGGER.removeHandler(handler);
            }
        }
    }

    @Test(timeout = 60000)
    public void aLongReplyArrivesWithoutAMaximum() throws Exception {
        for (final String impl : new String[]{JDK, JETTY}) {
            final MALEndpoint provider = answering(
                    transport(impl, "RequestResponse", "none", 0), "provider");
            final Consumer consumer = new Consumer(
                    transport(impl, "RequestResponse", "none", 0));
            assertEquals(impl, "reply of 5000000", consumer.request(provider, 10, 5000000));
        }
    }

    @Test
    public void aBodyIsDecompressedOnlyUpToTheMaximum() throws Exception {
        final byte[] compressed = HttpCompression.gzip(new byte[100000000], 9);
        HttpCompression.checkLength("gzip", Integer.toString(compressed.length), 1000000);
        final long before = AllocatedMemory.ofThisThread();
        try {
            HttpCompression.decode("gzip", compressed, 1000000);
            fail("more than the maximum was decompressed");
        } catch (BodyTooLargeException expected) {
            final long reserved = AllocatedMemory.ofThisThread() - before;
            assertTrue("reserved " + reserved + " bytes", reserved < 5000000);
        }
    }

    /**
     * Random data is longer in gzip than without it.
     */
    @Test
    public void theMaximumCountsTheMessageAndNotItsCompressedForm() throws Exception {
        final byte[] body = new byte[MAXIMUM];
        new Random(1).nextBytes(body);
        final byte[] compressed = HttpCompression.gzip(body, 9);
        assertTrue(compressed.length > MAXIMUM);
        HttpCompression.checkLength("gzip", Integer.toString(compressed.length), MAXIMUM);
        assertArrayEquals(body, HttpCompression.decode("gzip", compressed, MAXIMUM));
        assertArrayEquals(body, HttpCompression.decode(null, body, MAXIMUM));
        for (final String coding : new String[]{null, "", "identity"}) {
            try {
                HttpCompression.decode(coding, new byte[MAXIMUM + 1], MAXIMUM);
                fail(coding + ": a longer body is accepted");
            } catch (BodyTooLargeException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("20001"));
            }
        }
        for (final String[] refused : new String[][]{{null, "20001"}, {"", "20001"},
            {"gzip", "50000"}, {null, "3000000000"}}) {
            try {
                HttpCompression.checkLength(refused[0], refused[1], MAXIMUM);
                fail(refused[0] + ": " + refused[1] + " is accepted");
            } catch (BodyTooLargeException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains(refused[1]));
            }
        }
        for (final String none : new String[]{null, "", "unknown"}) {
            HttpCompression.checkLength(null, none, MAXIMUM);
        }
    }

    /**
     * Creates a transport.
     *
     * @param maximum The maximum message size, or zero to set none.
     */
    private ChainTransport transport(final String impl, final String mode,
            final String compression, final int maximum) throws Exception {
        final Map<String, String> properties = new HashMap<>();
        properties.put(PREFIX + "host", "127.0.0.1");
        properties.put(PREFIX + "port", Integer.toString(freePort()));
        properties.put(PREFIX + "bindingmode", mode);
        properties.put(PREFIX + "compression", compression);
        if (JETTY.equals(impl)) {
            properties.put(PREFIX + "serverimpl",
                    "esa.mo.mal.transport.http.api.jetty.JettyServer");
            properties.put(PREFIX + "clientimpl",
                    "esa.mo.mal.transport.http.api.jetty.JettyClient");
        }
        if (maximum > 0) {
            properties.put(PREFIX + "maxmessagebytes", Integer.toString(maximum));
        }
        final ChainTransport transport = new ChainTransport("malhttp",
                new HTTPBinding('/', false, properties), properties);
        transport.init();
        transports.add(transport);
        return transport;
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    /**
     * Creates an endpoint that answers each request with a reply as long as the
     * request asks for.
     */
    private static MALEndpoint answering(final ChainTransport transport, final String name)
            throws MALException {
        final MALEndpoint created = transport.createEndpoint(name, null, null);
        created.setMessageListener(new Listener() {
            @Override
            public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
                final MALMessageHeader header = message.getHeader();
                try {
                    final int length = (int) ((UInteger) message.getBody()
                            .getBodyElement(1, null)).getValue();
                    endpoint.sendMessage(endpoint.createMessage(new Blob(new byte[0]),
                            header.getFromURI(), Time.now(), InteractionType.REQUEST,
                            MALRequestOperation.REQUEST_RESPONSE_STAGE,
                            header.getTransactionId(), header.getServiceArea(),
                            header.getService(), header.getOperation(),
                            header.getAreaVersion(), false, new NamedValueList(), null,
                            new Identifier("r".repeat(length))));
                } catch (MALTransmitErrorException refused) {
                    // The consumer refuses a reply that is too long
                } catch (MALException ex) {
                    throw new IllegalStateException(ex);
                }
            }
        });
        created.startMessageDelivery();
        return created;
    }

    /**
     * Sends requests and waits for what comes back.
     */
    private final class Consumer {

        private final BlockingQueue<MALMessage> replies = new LinkedBlockingQueue<>();
        private final MALEndpoint endpoint;

        Consumer(final ChainTransport transport) throws MALException {
            endpoint = transport.createEndpoint("consumer", null, null);
            endpoint.setMessageListener(new Listener() {
                @Override
                public void onMessage(final MALEndpoint receiver, final MALMessage message) {
                    replies.add(message);
                }
            });
            endpoint.startMessageDelivery();
        }

        void send(final MALEndpoint provider, final int requestLength,
                final int replyLength) throws Exception {
            transaction++;
            endpoint.sendMessage(endpoint.createMessage(new Blob(new byte[0]),
                    provider.getURI(), Time.now(), InteractionType.REQUEST,
                    MALRequestOperation.REQUEST_STAGE, transaction,
                    new UShort(TestArea.AREA), new UShort(TestArea.SERVICE),
                    new UShort(TestArea.REQUEST), new UOctet((short) TestArea.AREA_VERSION),
                    false, new NamedValueList(), null,
                    new Identifier("n".repeat(requestLength)), new UInteger(replyLength)));
        }

        /**
         * @return The outcome of a request: the length of its reply, the number
         * of its error, or that nothing arrived.
         */
        String request(final MALEndpoint provider, final int requestLength,
                final int replyLength) throws Exception {
            send(provider, requestLength, replyLength);
            final MALMessage reply = replies.poll(5, TimeUnit.SECONDS);
            if (reply == null) {
                return "nothing";
            }
            assertEquals((Long) transaction, reply.getHeader().getTransactionId());
            if (reply.getHeader().getIsErrorMessage()) {
                final MOErrorException error = ((MALErrorBody) reply.getBody()).getError();
                assertTrue(String.valueOf(error.getExtraInformation()),
                        String.valueOf(error.getExtraInformation()).contains("Refused a message"));
                return "error " + error.getErrorNumber();
            }
            return "reply of " + ((Identifier) reply.getBody().getBodyElement(0, null))
                    .getValue().length();
        }
    }

    /**
     * A listener that handles single messages only.
     */
    private abstract static class Listener implements MALMessageListener {

        @Override
        public void onMessages(final MALEndpoint endpoint, final MALMessage[] messages) {
            for (final MALMessage message : messages) {
                onMessage(endpoint, message);
            }
        }

        @Override
        public void onInternalError(final MALEndpoint endpoint, final Throwable cause) {
            // not expected
        }

        @Override
        public void onTransmitError(final MALEndpoint endpoint, final MALMessageHeader header,
                final MOErrorException error, final Map qosMap) {
            // not expected
        }
    }
}

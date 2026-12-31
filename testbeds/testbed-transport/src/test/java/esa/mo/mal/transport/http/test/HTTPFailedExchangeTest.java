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
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.ccsds.moims.mo.mal.MALHelper;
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
import org.junit.After;
import static org.junit.Assert.assertEquals;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests that the consumer of a request gets an error when the HTTP exchange of
 * the request ends without an answer: the server closes the connection too
 * early, or answers with something that is not a MAL message.
 */
public class HTTPFailedExchangeTest {

    private static final String PREFIX = "org.ccsds.moims.mo.mal.transport.http.";
    private static final String ENCODING_PROPERTY
            = "org.ccsds.moims.mo.mal.encoding.protocol.malhttp";
    private static final String FIXED_BINARY
            = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";
    private static final String JETTY = "jetty";
    private static final String JDK = "jdk";
    private static final String NOTHING = "nothing";
    /** The headers of a reply, without its first and its last line. */
    static final String REPLY_HEADERS = "Content-Type: application/mal\r\n"
            + "X-MAL-Encoding: " + FIXED_BINARY + "\r\n"
            + "X-MAL-From: malhttp://127.0.0.1:1/provider\r\n"
            + "X-MAL-Version-Number: 1\r\n"
            + "X-MAL-Interaction-Type: REQUEST\r\n"
            + "X-MAL-Interaction-Stage: 2\r\n"
            + "X-MAL-Transaction-Id: 1\r\n"
            + "X-MAL-Service-Area: " + TestArea.AREA + "\r\n"
            + "X-MAL-Service: " + TestArea.SERVICE + "\r\n"
            + "X-MAL-Operation: " + TestArea.REQUEST + "\r\n"
            + "X-MAL-Area-Version: " + TestArea.AREA_VERSION + "\r\n"
            + "X-MAL-Is-Error-Message: False\r\n";

    private final List<AutoCloseable> open = new ArrayList<>();

    @BeforeClass
    public static void setUpClass() throws Exception {
        TestArea.register();
        System.setProperty(ENCODING_PROPERTY, FIXED_BINARY);
    }

    @After
    public void tearDown() throws Exception {
        for (final AutoCloseable resource : open) {
            resource.close();
        }
    }

    @Test(timeout = 60000)
    public void theConsumerIsToldWhenTheServerClosesTheConnectionTooEarly() throws Exception {
        final String[] broken = {
            "",
            "HTTP/1.1 200 OK\r\nContent-Type: applic",
            "HTTP/1.1 200 OK\r\n" + REPLY_HEADERS + "Content-Length: 1000\r\n\r\nthe first bytes"};
        for (final String impl : new String[]{JDK, JETTY}) {
            final Consumer consumer = new Consumer(impl, "RequestResponse");
            for (final String response : broken) {
                assertEquals(impl + ": " + response,
                        "error " + MALHelper.DELIVERY_FAILED_ERROR_NUMBER,
                        consumer.request(response));
            }
        }
    }

    /**
     * An HTTP error becomes the MAL error of CCSDS 524.3-B-1, table 3-5. The
     * server can be one that knows nothing about the MAL.
     */
    @Test(timeout = 60000)
    public void anHttpErrorBecomesItsMALError() throws Exception {
        final Map<Integer, UInteger> errors = new HashMap<>();
        errors.put(400, MALHelper.BAD_ENCODING_ERROR_NUMBER);
        errors.put(403, MALHelper.AUTHORISATION_FAIL_ERROR_NUMBER);
        errors.put(404, MALHelper.DESTINATION_UNKNOWN_ERROR_NUMBER);
        errors.put(500, MALHelper.INTERNAL_ERROR_NUMBER);
        errors.put(503, MALHelper.DESTINATION_TRANSIENT_ERROR_NUMBER);
        // Not in the table: the message is too long
        errors.put(413, MALHelper.INTERNAL_ERROR_NUMBER);
        for (final String impl : new String[]{JDK, JETTY}) {
            for (final String mode : new String[]{"RequestResponse", "NoResponse", "NoEncoding"}) {
                final Consumer consumer = new Consumer(impl, mode);
                for (final Map.Entry<Integer, UInteger> error : errors.entrySet()) {
                    assertEquals(impl + ", " + mode + ", " + error.getKey(),
                            "error " + error.getValue(), consumer.request("HTTP/1.1 "
                                    + error.getKey() + " Refused\r\nContent-Length: 0\r\n\r\n"));
                }
            }
        }
    }

    @Test(timeout = 60000)
    public void theConsumerIsToldWhenTheAnswerIsNotItsReply() throws Exception {
        final Map<String, UInteger> answers = new HashMap<>();
        // From a server that knows nothing about the MAL
        answers.put("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: 6\r\n\r\n<html>",
                MALHelper.DELIVERY_FAILED_ERROR_NUMBER);
        answers.put("HTTP/1.1 204 No Content\r\n\r\n", MALHelper.DELIVERY_FAILED_ERROR_NUMBER);
        // In an encoding that the consumer does not know
        answers.put("HTTP/1.1 200 OK\r\n" + REPLY_HEADERS.replace(FIXED_BINARY, "unknown")
                + "Content-Length: 4\r\n\r\ntest", MALHelper.BAD_ENCODING_ERROR_NUMBER);
        // With a header that cannot be read
        answers.put("HTTP/1.1 200 OK\r\n" + REPLY_HEADERS.replace("Id: 1", "Id: one")
                + "Content-Length: 4\r\n\r\ntest", MALHelper.INTERNAL_ERROR_NUMBER);
        for (final String impl : new String[]{JDK, JETTY}) {
            final Consumer consumer = new Consumer(impl, "RequestResponse");
            for (final Map.Entry<String, UInteger> answer : answers.entrySet()) {
                assertEquals(impl + ": " + answer.getKey(), "error " + answer.getValue(),
                        consumer.request(answer.getKey()));
            }
        }
    }

    /**
     * The JDK client sends a request only once, so it follows no redirection.
     */
    @Test(timeout = 60000)
    public void aRedirectionIsAnError() throws Exception {
        for (final String mode : new String[]{"RequestResponse", "NoResponse", "NoEncoding"}) {
            assertEquals(mode, "error " + MALHelper.DELIVERY_FAILED_ERROR_NUMBER,
                    new Consumer(JDK, mode).request("HTTP/1.1 307 Temporary Redirect\r\n"
                            + "Location: http://127.0.0.1:1/provider\r\nContent-Length: 0\r\n\r\n"));
        }
    }

    /**
     * In these modes, the answer comes in an exchange of its own.
     */
    @Test(timeout = 60000)
    public void anEmptyResponseIsNoErrorWhenTheAnswerComesSeparately() throws Exception {
        for (final String impl : new String[]{JDK, JETTY}) {
            for (final String mode : new String[]{"NoResponse", "NoEncoding"}) {
                final Consumer consumer = new Consumer(impl, mode);
                assertEquals(impl + ", " + mode, NOTHING, consumer.outcome(
                        InteractionType.REQUEST, "HTTP/1.1 204 No Content\r\n\r\n", 1));
                assertEquals(impl + ", " + mode,
                        "error " + MALHelper.DELIVERY_FAILED_ERROR_NUMBER, consumer.request(""));
            }
        }
    }

    /**
     * Nobody waits for the answer to a SEND.
     */
    @Test(timeout = 60000)
    public void aMessageWithoutAnAnswerIsNotReported() throws Exception {
        final Consumer consumer = new Consumer(JDK, "RequestResponse");
        assertEquals(NOTHING, consumer.outcome(InteractionType.SEND,
                "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n", 1));
        assertEquals(NOTHING, consumer.outcome(InteractionType.SEND, "", 1));
    }

    /**
     * The provider can have received a request that it did not answer. With a
     * second copy of it, the operation would run twice.
     */
    @Test(timeout = 60000)
    public void aRequestWithoutAnAnswerIsSentOnce() throws Exception {
        for (final String impl : new String[]{JDK, JETTY}) {
            for (final String mode : new String[]{"RequestResponse", "NoResponse", "NoEncoding"}) {
                final Consumer consumer = new Consumer(impl, mode);
                consumer.request("");
                assertEquals(impl + ", " + mode, 1, consumer.received.get());
            }
        }
    }

    /**
     * Each message has a client of its own, and a client of Jetty has threads.
     */
    @Test(timeout = 60000)
    public void aFailedExchangeLeavesNoThreadsBehind() throws Exception {
        final Set<Thread> before = Thread.getAllStackTraces().keySet();
        for (final String mode : new String[]{"RequestResponse", "NoResponse", "NoEncoding"}) {
            final Consumer consumer = new Consumer(JETTY, mode);
            consumer.request("");
            consumer.server.close();
            consumer.request("The connection is refused");
            consumer.provider = new URI("malhttp://127.0.0.1/not a valid address");
            consumer.request("Nothing is sent");
        }
        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (jettyClientThreads(before) > 0 && System.nanoTime() < end) {
            Thread.sleep(20);
        }
        assertEquals(0, jettyClientThreads(before));
    }

    private static long jettyClientThreads(final Set<Thread> before) {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> !before.contains(thread))
                .filter(thread -> thread.getName().startsWith("HttpClient@")).count();
    }

    /**
     * Sends messages to a server that answers each of them with a given text,
     * and then closes the connection.
     */
    private final class Consumer {

        private final BlockingQueue<String> told = new LinkedBlockingQueue<>();
        private final AtomicInteger received = new AtomicInteger();
        private final ServerSocket server;
        private final MALEndpoint endpoint;
        private volatile URI provider;
        private volatile String response;

        Consumer(final String impl, final String mode) throws Exception {
            server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
            open.add(server);
            final Thread thread = new Thread(this::answer);
            thread.setDaemon(true);
            thread.start();
            provider = new URI("malhttp://127.0.0.1:" + server.getLocalPort() + "/provider");

            final Map<String, String> properties = new HashMap<>();
            properties.put(PREFIX + "host", "127.0.0.1");
            try (ServerSocket free = new ServerSocket(0)) {
                properties.put(PREFIX + "port", Integer.toString(free.getLocalPort()));
            }
            properties.put(PREFIX + "bindingmode", mode);
            if (JETTY.equals(impl)) {
                properties.put(PREFIX + "clientimpl",
                        "esa.mo.mal.transport.http.api.jetty.JettyClient");
            }
            final ChainTransport transport = new ChainTransport("malhttp",
                    new HTTPBinding('/', false, properties), properties);
            transport.init();
            open.add(transport::close);
            endpoint = transport.createEndpoint("consumer", null, null);
            endpoint.setMessageListener(new Listener(told));
            endpoint.startMessageDelivery();
        }

        String request(final String answer) throws Exception {
            return outcome(InteractionType.REQUEST, answer, 10);
        }

        /**
         * @return What the sender of a message gets within a time: an error, a
         * reply, or nothing.
         */
        String outcome(final InteractionType type, final String answer, final int seconds)
                throws Exception {
            response = answer;
            final boolean isRequest = InteractionType.REQUEST.equals(type);
            final Object[] body = isRequest
                    ? new Object[]{new Identifier("name"), new UInteger(1)}
                    : new Object[]{new Identifier("name")};
            try {
                endpoint.sendMessage(endpoint.createMessage(new Blob(new byte[0]), provider,
                        Time.now(), type, isRequest ? MALRequestOperation.REQUEST_STAGE
                                : MALSendOperation.SEND_STAGE, 1L, new UShort(TestArea.AREA),
                        new UShort(TestArea.SERVICE),
                        new UShort(isRequest ? TestArea.REQUEST : TestArea.PING),
                        new UOctet((short) TestArea.AREA_VERSION), false, new NamedValueList(),
                        null, body));
            } catch (MALTransmitErrorException ex) {
                return "error " + ex.getStandardError().getErrorNumber();
            }
            final String outcome = told.poll(seconds, TimeUnit.SECONDS);
            return (outcome != null) ? outcome : NOTHING;
        }

        private void answer() {
            while (!server.isClosed()) {
                try (Socket socket = server.accept()) {
                    readRequest(socket.getInputStream());
                    received.incrementAndGet();
                    socket.getOutputStream().write(
                            response.getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().flush();
                } catch (IOException ex) {
                    // The client is gone, or the test has ended
                }
            }
        }
    }

    private static void readRequest(final InputStream input) throws IOException {
        final ByteArrayOutputStream head = new ByteArrayOutputStream();
        String text = "";
        while (!text.endsWith("\r\n\r\n")) {
            final int next = input.read();
            if (next < 0) {
                throw new IOException("The request ended early");
            }
            head.write(next);
            text = head.toString(StandardCharsets.US_ASCII);
        }
        for (final String line : text.split("\r\n")) {
            if (line.toLowerCase().startsWith("content-length:")) {
                input.readNBytes(Integer.parseInt(line.substring(15).trim()));
            }
        }
    }

    /**
     * Keeps what the endpoint is told.
     */
    private static final class Listener implements MALMessageListener {

        private final BlockingQueue<String> told;

        Listener(final BlockingQueue<String> told) {
            this.told = told;
        }

        @Override
        public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
            told.add("a message");
        }

        @Override
        public void onMessages(final MALEndpoint endpoint, final MALMessage[] messages) {
            told.add("messages");
        }

        @Override
        public void onInternalError(final MALEndpoint endpoint, final Throwable cause) {
            told.add("an internal error");
        }

        @Override
        public void onTransmitError(final MALEndpoint endpoint, final MALMessageHeader header,
                final MOErrorException error, final Map qosMap) {
            told.add("error " + error.getErrorNumber());
        }
    }
}

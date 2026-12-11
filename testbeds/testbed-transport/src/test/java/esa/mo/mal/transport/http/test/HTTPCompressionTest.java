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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import esa.mo.mal.impl.transport.ChainTransport;
import esa.mo.mal.transport.http.HTTPBinding;
import esa.mo.mal.transport.http.api.IHttpResponse;
import esa.mo.mal.transport.http.util.HttpApiImplException;
import esa.mo.mal.transport.http.util.HttpCompression;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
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
import org.junit.After;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * The gzip content coding of the HTTP transport: the coding itself and the
 * reading of its headers; a compressing client sends a request in gzip and
 * accepts a reply in gzip; and requests and replies cross transports with
 * compression on either side, with the default and the Jetty implementations,
 * in both binding modes that carry replies.
 */
public class HTTPCompressionTest {

    private static final String PREFIX = "org.ccsds.moims.mo.mal.transport.http.";
    private static final String ENCODING_PROPERTY = "org.ccsds.moims.mo.mal.encoding.protocol.malhttp";
    private static final String XML = "esa.mo.mal.encoder.xml.XMLStreamFactory";
    private static final String JETTY = "jetty";
    private static final String JDK = "jdk";

    private final List<ChainTransport> transports = new ArrayList<>();

    @BeforeClass
    public static void setUpClass() throws Exception {
        TestArea.register();
        System.setProperty(ENCODING_PROPERTY, XML);
    }

    @After
    public void tearDown() throws MALException {
        for (final ChainTransport transport : transports) {
            transport.close();
        }
    }

    @Test
    public void bodiesSurviveTheCodingAndUnknownCodingsAreRejected() throws Exception {
        final byte[] body = "<body>repeated repeated repeated repeated</body>"
                .getBytes(StandardCharsets.UTF_8);
        final byte[] compressed = HttpCompression.gzip(body, 9);
        assertEquals(0x1f, compressed[0] & 0xFF);
        assertEquals(0x8b, compressed[1] & 0xFF);
        assertArrayEquals(body, HttpCompression.gunzip(compressed));
        assertArrayEquals(body, HttpCompression.decode("gzip", compressed));
        assertArrayEquals(body, HttpCompression.decode("GZIP", compressed));
        assertArrayEquals(body, HttpCompression.decode(null, body));
        assertArrayEquals(body, HttpCompression.decode("", body));
        assertArrayEquals(body, HttpCompression.decode("identity", body));
        try {
            HttpCompression.decode("br", body);
            fail("an unsupported coding is accepted");
        } catch (HttpApiImplException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("br"));
        }
        try {
            HttpCompression.decode("gzip", body);
            fail("a body that is not gzip is accepted");
        } catch (HttpApiImplException expected) {
            // not valid gzip
        }
    }

    @Test
    public void theAcceptEncodingHeaderIsRead() {
        assertTrue(HttpCompression.acceptsGzip("gzip"));
        assertTrue(HttpCompression.acceptsGzip("deflate, gzip;q=0.5"));
        assertTrue(HttpCompression.acceptsGzip("*"));
        assertFalse(HttpCompression.acceptsGzip(null));
        assertFalse(HttpCompression.acceptsGzip(""));
        assertFalse(HttpCompression.acceptsGzip("deflate, br"));
        assertFalse(HttpCompression.acceptsGzip("gzip;q=0"));
    }

    @Test
    public void compressionIsASettingWithADefault() throws Exception {
        assertEquals(HttpCompression.NO_COMPRESSION, HttpCompression.compressionLevel(null));
        final Map<String, String> properties = new HashMap<>();
        assertEquals(HttpCompression.NO_COMPRESSION, HttpCompression.compressionLevel(properties));
        properties.put(HttpCompression.PROPERTY_COMPRESSION, "gzip");
        assertEquals(HttpCompression.DEFAULT_COMPRESSION_LEVEL,
                HttpCompression.compressionLevel(properties));
        properties.put(HttpCompression.PROPERTY_COMPRESSION_LEVEL, "1");
        assertEquals(1, HttpCompression.compressionLevel(properties));
        for (final String[] invalid : new String[][]{
            {HttpCompression.PROPERTY_COMPRESSION, "deflate"},
            {HttpCompression.PROPERTY_COMPRESSION_LEVEL, "10"}}) {
            final Map<String, String> bad = new HashMap<>(properties);
            bad.put(invalid[0], invalid[1]);
            try {
                HttpCompression.compressionLevel(bad);
                fail(invalid[0] + "=" + invalid[1] + " is accepted");
            } catch (MALException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains(invalid[0]));
            }
        }
    }

    @Test
    public void aCompressedReplyNamesItsCoding() throws Exception {
        final Map<String, String> headers = new HashMap<>();
        final ByteArrayOutputStream written = new ByteArrayOutputStream();
        final IHttpResponse recording = new IHttpResponse() {
            @Override
            public void setStatusCode(final int statusCode) {
            }

            @Override
            public void setReferer(final String referer) {
            }

            @Override
            public void setResponseHeader(final String headerName, final String headerValue) {
                headers.put(headerName, headerValue);
            }

            @Override
            public void writeFullResponseBody(final byte[] data) {
                written.write(data, 0, data.length);
            }

            @Override
            public void send() {
            }
        };
        final byte[] body = "<reply/>".getBytes(StandardCharsets.UTF_8);
        HttpCompression.compressing(recording, 6).writeFullResponseBody(body);
        assertEquals("gzip", headers.get(HttpCompression.CONTENT_ENCODING));
        assertArrayEquals(body, HttpCompression.gunzip(written.toByteArray()));
    }

    private ChainTransport transport(final String impl, final String mode, final boolean compress)
            throws Exception {
        final Map<String, String> properties = new HashMap<>();
        properties.put(PREFIX + "host", "127.0.0.1");
        properties.put(PREFIX + "port", Integer.toString(freePort()));
        properties.put(PREFIX + "bindingmode", mode);
        if (JETTY.equals(impl)) {
            properties.put(PREFIX + "serverimpl", "esa.mo.mal.transport.http.api.jetty.JettyServer");
            properties.put(PREFIX + "clientimpl", "esa.mo.mal.transport.http.api.jetty.JettyClient");
        }
        if (compress) {
            properties.put(HttpCompression.PROPERTY_COMPRESSION, "gzip");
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
     * Reads one HTTP request from a socket: its head, as lower-case lines, and
     * its body.
     */
    private static String[] readRequest(final Socket socket, final ByteArrayOutputStream body)
            throws Exception {
        final InputStream in = socket.getInputStream();
        final ByteArrayOutputStream head = new ByteArrayOutputStream();
        int matched = 0;
        while (matched < 4) {
            final int octet = in.read();
            if (octet < 0) {
                break;
            }
            head.write(octet);
            matched = (octet == "\r\n\r\n".charAt(matched)) ? matched + 1
                    : ((octet == '\r') ? 1 : 0);
        }
        final String[] lines = head.toString("ISO-8859-1").toLowerCase(Locale.ROOT).split("\r\n");
        int length = 0;
        for (final String line : lines) {
            if (line.startsWith("content-length:")) {
                length = Integer.parseInt(line.substring(15).trim());
            }
        }
        for (int i = 0; i < length; i++) {
            body.write(in.read());
        }
        return lines;
    }

    private void aCompressingClientSendsGzip(final String impl) throws Exception {
        final ChainTransport consumer = transport(impl, "NoResponse", true);
        try (ServerSocket peer = new ServerSocket(0)) {
            peer.setSoTimeout(20000);
            // The peer answers from its own thread: a client may wait for the
            // answer before its send returns.
            final BlockingQueue<Object> request = new LinkedBlockingQueue<>();
            final Thread server = new Thread(() -> {
                try (Socket accepted = peer.accept()) {
                    final ByteArrayOutputStream body = new ByteArrayOutputStream();
                    request.add(Arrays.asList(readRequest(accepted, body)));
                    request.add(body.toByteArray());
                    final OutputStream out = accepted.getOutputStream();
                    out.write("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\n\r\n"
                            .getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                } catch (Exception ex) {
                    request.add(ex);
                }
            }, "http-peer");
            server.start();
            final MALEndpoint endpoint = consumer.createEndpoint("consumer", null, null);
            endpoint.sendMessage(endpoint.createMessage(new Blob(new byte[0]),
                    new URI("malhttp://127.0.0.1:" + peer.getLocalPort() + "/provider"), Time.now(),
                    InteractionType.SEND, MALSendOperation.SEND_STAGE, 1L,
                    new UShort(TestArea.AREA), new UShort(TestArea.SERVICE),
                    new UShort(TestArea.PING), new UOctet((short) TestArea.AREA_VERSION), false,
                    new NamedValueList(), null, new Identifier("ping-gzip")));
            final Object head = request.poll(20, TimeUnit.SECONDS);
            assertTrue(impl + ": " + head, head instanceof List);
            assertTrue(impl + ": " + head, ((List<?>) head).contains("content-encoding: gzip"));
            assertTrue(impl + ": " + head, ((List<?>) head).contains("accept-encoding: gzip"));
            final String decoded = new String(HttpCompression.gunzip(
                    (byte[]) request.poll(20, TimeUnit.SECONDS)), StandardCharsets.UTF_8);
            assertTrue(impl + ": " + decoded, decoded.contains("ping-gzip"));
            server.join(20000);
        }
    }

    @Test(timeout = 60000)
    public void theDefaultClientSendsARequestInGzip() throws Exception {
        aCompressingClientSendsGzip(JDK);
    }

    @Test(timeout = 60000)
    public void theJettyClientSendsARequestInGzip() throws Exception {
        aCompressingClientSendsGzip(JETTY);
    }

    /**
     * Sends requests from a consumer to a provider that answers each, and
     * checks every reply arrives.
     */
    private void requestsAreAnswered(final String providerImpl, final boolean providerCompresses,
            final String consumerImpl, final boolean consumerCompresses, final String mode)
            throws Exception {
        final ChainTransport provider = transport(providerImpl, mode, providerCompresses);
        final ChainTransport consumer = transport(consumerImpl, mode, consumerCompresses);
        final String label = providerImpl + (providerCompresses ? " gzip" : "") + " provider, "
                + consumerImpl + (consumerCompresses ? " gzip" : "") + " consumer, " + mode;
        final MALEndpoint providerEndpoint = provider.createEndpoint("provider", null, null);
        providerEndpoint.setMessageListener(new Listener() {
            @Override
            public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
                final MALMessageHeader header = message.getHeader();
                try {
                    final String name = ((Identifier) message.getBody()
                            .getBodyElement(0, null)).getValue();
                    endpoint.sendMessage(endpoint.createMessage(new Blob(new byte[0]),
                            header.getFromURI(), Time.now(), InteractionType.REQUEST,
                            MALRequestOperation.REQUEST_RESPONSE_STAGE,
                            header.getTransactionId(), header.getServiceArea(),
                            header.getService(), header.getOperation(),
                            header.getAreaVersion(), false, new NamedValueList(), null,
                            new Identifier("reply-" + name)));
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            }
        });
        providerEndpoint.startMessageDelivery();
        final BlockingQueue<MALMessage> replies = new LinkedBlockingQueue<>();
        final MALEndpoint consumerEndpoint = consumer.createEndpoint("consumer", null, null);
        consumerEndpoint.setMessageListener(new Listener() {
            @Override
            public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
                replies.add(message);
            }
        });
        consumerEndpoint.startMessageDelivery();
        for (int i = 0; i < 5; i++) {
            consumerEndpoint.sendMessage(consumerEndpoint.createMessage(new Blob(new byte[0]),
                    providerEndpoint.getURI(), Time.now(), InteractionType.REQUEST,
                    MALRequestOperation.REQUEST_STAGE, (long) i, new UShort(TestArea.AREA),
                    new UShort(TestArea.SERVICE), new UShort(TestArea.REQUEST),
                    new UOctet((short) TestArea.AREA_VERSION), false, new NamedValueList(),
                    null, new Identifier("r" + i), new UInteger(i)));
            final MALMessage reply = replies.poll(20, TimeUnit.SECONDS);
            assertNotNull(label + ": reply " + i, reply);
            assertEquals(label, new Identifier("reply-r" + i),
                    reply.getBody().getBodyElement(0, null));
        }
    }

    @Test(timeout = 120000)
    public void requestsAreAnsweredWithCompressionOnEitherSide() throws Exception {
        for (final String mode : new String[]{"RequestResponse", "NoResponse"}) {
            for (final String providerImpl : new String[]{JDK, JETTY}) {
                for (final String consumerImpl : new String[]{JDK, JETTY}) {
                    requestsAreAnswered(providerImpl, true, consumerImpl, true, mode);
                    requestsAreAnswered(providerImpl, true, consumerImpl, false, mode);
                    requestsAreAnswered(providerImpl, false, consumerImpl, true, mode);
                }
            }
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

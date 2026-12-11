/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import esa.mo.mal.impl.transport.ChainTransport;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.zip.InflaterInputStream;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALRequestOperation;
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
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.junit.After;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Stream compression of MAL/TCP connections: a compressing link starts its
 * stream with the octets 00 00 00 01 and sends a zlib stream of its frames; a
 * receiver decompresses a stream that starts so and reads any other as before;
 * each direction is compressed or not on its own; and MAL requests and
 * replies cross transports with compression on either side.
 */
public class TCPIPCompressionTest {

    private static final String ENCODING_PROPERTY = "org.ccsds.moims.mo.mal.encoding.protocol.maltcp";
    private static final String FIXED_BINARY = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";

    private final List<TCPIPLinkDriver> drivers = new ArrayList<>();
    private final List<ChainTransport> transports = new ArrayList<>();

    @BeforeClass
    public static void registerTestArea() throws MALException {
        TestArea.register();
        System.setProperty(ENCODING_PROPERTY, FIXED_BINARY);
    }

    @After
    public void tearDown() throws MALException {
        for (final TCPIPLinkDriver driver : drivers) {
            driver.close();
        }
        for (final ChainTransport transport : transports) {
            transport.close();
        }
    }

    private static ByteBuffer repetitiveFrame(final int size, final int seed) {
        final ByteBuffer frame = ByteBuffer.allocate(size);
        frame.putInt(size);
        for (int i = 4; i < size; i++) {
            frame.put((byte) ("malsppheader".charAt((i + seed) % 12)));
        }
        frame.flip();
        return frame;
    }

    private static ByteBuffer randomFrame(final int size, final long seed) {
        final byte[] bytes = new byte[size];
        new Random(seed).nextBytes(bytes);
        ByteBuffer.wrap(bytes).putInt(0, size);
        return ByteBuffer.wrap(bytes);
    }

    private static byte[] bytes(final ByteBuffer buffer) {
        final byte[] out = new byte[buffer.remaining()];
        buffer.duplicate().get(out);
        return out;
    }

    private TCPIPLinkDriver register(final TCPIPLinkDriver driver) {
        drivers.add(driver);
        return driver;
    }

    @Test(timeout = 60000)
    public void aCompressingLinkSendsTheMarkerThenAZlibStreamOfItsFrames() throws Exception {
        final List<ByteBuffer> sent = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            sent.add(repetitiveFrame(300, i));
        }
        final ByteArrayOutputStream wire = new ByteArrayOutputStream();
        try (ServerSocket peer = new ServerSocket(0)) {
            final TCPIPLinkDriver client = register(TCPIPLinkDriver.client().withCompression(6));
            client.listen((source, frame) -> {
            });
            final Link link = client.connect(new URI("maltcp://127.0.0.1:" + peer.getLocalPort()),
                    Collections.<String, Object>emptyMap());
            try (Socket accepted = peer.accept()) {
                for (final ByteBuffer frame : sent) {
                    link.send(frame.duplicate());
                }
                link.close();
                final InputStream in = accepted.getInputStream();
                final byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    wire.write(buffer, 0, read);
                }
            }
        }
        final byte[] raw = wire.toByteArray();
        assertArrayEquals("the marker", new byte[]{0, 0, 0, 1}, Arrays.copyOf(raw, 4));
        final DataInputStream inflated = new DataInputStream(new InflaterInputStream(
                new ByteArrayInputStream(raw, 4, raw.length - 4)));
        for (int i = 0; i < sent.size(); i++) {
            final byte[] frame = new byte[300];
            inflated.readFully(frame);
            assertArrayEquals("frame " + i, bytes(sent.get(i)), frame);
        }
        assertTrue("repeated frames compress: " + raw.length + " octets for " + 300 * sent.size(),
                raw.length * 10 < 300 * sent.size());
    }

    /**
     * Sends frames from a client to a server, and from the server back over
     * the accepted connection, and checks both arrive intact.
     */
    private void exchange(final TCPIPLinkDriver serverDriver, final TCPIPLinkDriver clientDriver)
            throws Exception {
        final List<ByteBuffer> sent = new ArrayList<>();
        for (final int size : new int[]{4, 5, 100, 65536, 1000000}) {
            sent.add(repetitiveFrame(size, size));
        }
        sent.add(randomFrame(200000, 1));
        for (int i = 0; i < 500; i++) {
            sent.add(repetitiveFrame(16 + i % 50, i));
        }
        final List<byte[]> atServer = new CopyOnWriteArrayList<>();
        final List<byte[]> atClient = new CopyOnWriteArrayList<>();
        final CountDownLatch serverDone = new CountDownLatch(sent.size());
        final CountDownLatch clientDone = new CountDownLatch(sent.size());
        final Link[] accepted = new Link[1];
        final CountDownLatch acceptedLink = new CountDownLatch(1);
        final InboundSink serverSink = (source, frame) -> {
            accepted[0] = source;
            acceptedLink.countDown();
            atServer.add(bytes(frame));
            serverDone.countDown();
        };
        register(serverDriver).listen(serverSink);
        register(clientDriver).listen((source, frame) -> {
            atClient.add(bytes(frame));
            clientDone.countDown();
        });
        final Link link = clientDriver.connect(new URI("maltcp://127.0.0.1:"
                + serverDriver.localPort()), Collections.<String, Object>emptyMap());
        for (final ByteBuffer frame : sent) {
            link.send(frame.duplicate());
        }
        assertTrue("the frames reach the server", serverDone.await(30, TimeUnit.SECONDS));
        assertTrue(acceptedLink.await(1, TimeUnit.SECONDS));
        for (final ByteBuffer frame : sent) {
            accepted[0].send(frame.duplicate());
        }
        assertTrue("the frames reach the client", clientDone.await(30, TimeUnit.SECONDS));
        for (int i = 0; i < sent.size(); i++) {
            assertArrayEquals("frame " + i + " at the server", bytes(sent.get(i)), atServer.get(i));
            assertArrayEquals("frame " + i + " at the client", bytes(sent.get(i)), atClient.get(i));
        }
    }

    private static TCPIPLinkDriver server() {
        return TCPIPLinkDriver.server(new InetSocketAddress("127.0.0.1", 0));
    }

    @Test(timeout = 60000)
    public void framesArriveIntactWhenTheClientCompresses() throws Exception {
        exchange(server(), TCPIPLinkDriver.client().withCompression(6));
    }

    @Test(timeout = 60000)
    public void framesArriveIntactWhenTheServerCompresses() throws Exception {
        exchange(server().withCompression(1), TCPIPLinkDriver.client());
    }

    @Test(timeout = 60000)
    public void framesArriveIntactWhenBothCompress() throws Exception {
        exchange(server().withCompression(9), TCPIPLinkDriver.client().withCompression(6));
    }

    @Test
    public void compressionIsASettingWithADefault() throws Exception {
        assertEquals(TCPIPLink.NO_COMPRESSION, TCPIPBinding.compressionLevel(null));
        final Map<String, String> properties = new HashMap<>();
        assertEquals(TCPIPLink.NO_COMPRESSION, TCPIPBinding.compressionLevel(properties));
        properties.put(TCPIPBinding.PROPERTY_COMPRESSION, "none");
        assertEquals(TCPIPLink.NO_COMPRESSION, TCPIPBinding.compressionLevel(properties));
        properties.put(TCPIPBinding.PROPERTY_COMPRESSION, "deflate");
        assertEquals(TCPIPBinding.DEFAULT_COMPRESSION_LEVEL, TCPIPBinding.compressionLevel(properties));
        properties.put(TCPIPBinding.PROPERTY_COMPRESSION_LEVEL, "9");
        assertEquals(9, TCPIPBinding.compressionLevel(properties));
        for (final String[] invalid : new String[][]{
            {TCPIPBinding.PROPERTY_COMPRESSION, "zstd"}, {TCPIPBinding.PROPERTY_COMPRESSION_LEVEL, "0"},
            {TCPIPBinding.PROPERTY_COMPRESSION_LEVEL, "fast"}}) {
            final Map<String, String> bad = new HashMap<>(properties);
            bad.put(invalid[0], invalid[1]);
            try {
                TCPIPBinding.compressionLevel(bad);
                fail(invalid[0] + "=" + invalid[1] + " is accepted");
            } catch (MALException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains(invalid[0]));
            }
        }
    }

    private ChainTransport transport(final int serverPort, final boolean compress)
            throws Exception {
        final Map<String, String> properties = new HashMap<>();
        if (serverPort > 0) {
            properties.put("org.ccsds.moims.mo.mal.transport.tcpip.host", "127.0.0.1");
            properties.put("org.ccsds.moims.mo.mal.transport.tcpip.port",
                    Integer.toString(serverPort));
        }
        if (compress) {
            properties.put(TCPIPBinding.PROPERTY_COMPRESSION, "deflate");
        }
        final ChainTransport transport = new ChainTransport("maltcp",
                new TCPIPBinding('/', true, properties), properties);
        transport.init();
        transports.add(transport);
        return transport;
    }

    private static int freePort() throws Exception {
        try (ServerSocket probe = new ServerSocket(0)) {
            return probe.getLocalPort();
        }
    }

    /**
     * Sends requests from a consumer to a provider that answers each, over one
     * connection, and checks every reply arrives.
     */
    private void requestsAreAnswered(final boolean consumerCompresses,
            final boolean providerCompresses) throws Exception {
        final ChainTransport provider = transport(freePort(), providerCompresses);
        final ChainTransport consumer = transport(-1, consumerCompresses);
        final MALEndpoint providerEndpoint = provider.createEndpoint("provider", null, null);
        providerEndpoint.setMessageListener(new Listener() {
            @Override
            public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
                try {
                    endpoint.sendMessage(endpoint.createMessage(new Blob(),
                            new URI(message.getHeader().getFrom().getValue()), Time.now(),
                            InteractionType.REQUEST, MALRequestOperation.REQUEST_RESPONSE_STAGE,
                            message.getHeader().getTransactionId(), new UShort(TestArea.AREA),
                            new UShort(TestArea.SERVICE), new UShort(TestArea.REQUEST),
                            new UOctet(TestArea.AREA_VERSION), false, new NamedValueList(), null,
                            new Identifier("reply-" + message.getHeader().getTransactionId())));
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
        for (int i = 1; i <= 20; i++) {
            consumerEndpoint.sendMessage(consumerEndpoint.createMessage(new Blob(),
                    providerEndpoint.getURI(), Time.now(), InteractionType.REQUEST,
                    MALRequestOperation.REQUEST_STAGE, (long) i, new UShort(TestArea.AREA),
                    new UShort(TestArea.SERVICE), new UShort(TestArea.REQUEST),
                    new UOctet(TestArea.AREA_VERSION), false, new NamedValueList(), null,
                    new Identifier("request"), new UInteger(i)));
            final MALMessage reply = replies.poll(10, TimeUnit.SECONDS);
            assertNotNull("reply " + i, reply);
            assertEquals(new Identifier("reply-" + i), reply.getBody().getBodyElement(0, null));
        }
    }

    @Test(timeout = 60000)
    public void requestsAreAnsweredWhenTheConsumerCompresses() throws Exception {
        requestsAreAnswered(true, false);
    }

    @Test(timeout = 60000)
    public void requestsAreAnsweredWhenTheProviderCompresses() throws Exception {
        requestsAreAnswered(false, true);
    }

    @Test(timeout = 60000)
    public void requestsAreAnsweredWhenBothCompress() throws Exception {
        requestsAreAnswered(true, true);
    }

    /**
     * A listener that ignores what it is not given to handle.
     */
    private static class Listener implements MALMessageListener {

        @Override
        public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
            // not used
        }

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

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
package esa.mo.mal.impl.transport;

import esa.mo.mal.transport.file.FileBinding;
import esa.mo.mal.transport.http.HTTPBinding;
import esa.mo.mal.transport.rmi.RMIBinding;
import esa.mo.mal.transport.tcpip.TCPIPBinding;
import esa.mo.mal.transport.zmtp.ZMTPBinding;
import esa.mo.mal.transport.zmtp.ZMTPURIMapping;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALSendOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;
import org.junit.After;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests the maximum message size over each transport: a receiver that sets one
 * takes the messages within it, refuses a longer one, also one that is short
 * only while it is compressed, and goes on receiving afterwards. A receiver
 * without one takes the longer message too. SPP is tested by
 * {@link esa.mo.mal.transport.spp.SPPTransportRoundTripTest}, and what the sender
 * learns over HTTP by
 * {@link esa.mo.mal.transport.http.test.HTTPMaxMessageBytesTest}.
 */
public class MaxMessageBytesTest {

    private static final String PREFIX = "org.ccsds.moims.mo.mal.transport.";
    private static final String MAXIMUM = "20000";
    private static final int SHORT = 100;
    private static final int WITHIN = 15000;
    private static final int BEYOND = 30000;
    private static final String FIXED_BINARY
            = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";

    private final List<ChainTransport> transports = new ArrayList<>();

    /**
     * Creates one transport of the protocol under test.
     */
    @FunctionalInterface
    private interface Factory {

        ChainTransport create(Map<String, String> properties) throws Exception;
    }

    @BeforeClass
    public static void setUpClass() throws Exception {
        TestArea.register();
        for (final String protocol : new String[]{"maltcp", "malzmtp", "malhttp", "rmi",
            "malfile"}) {
            System.setProperty(MALElementStreamFactory.FACTORY_PROP_NAME_PREFIX + "." + protocol,
                    FIXED_BINARY);
        }
    }

    @After
    public void tearDown() throws Exception {
        for (final ChainTransport transport : transports) {
            transport.close();
        }
    }

    @Test(timeout = 60000)
    public void overTcp() throws Exception {
        theMaximumHolds(PREFIX + "tcpip.", tcp("none"));
    }

    @Test(timeout = 60000)
    public void overCompressedTcp() throws Exception {
        theMaximumHolds(PREFIX + "tcpip.", tcp("deflate"));
    }

    @Test(timeout = 60000)
    public void overZmtp() throws Exception {
        theMaximumHolds(PREFIX + "zmtp.", properties -> {
            properties.put(PREFIX + "zmtp.localuri", "malzmtp://127.0.0.1:" + freePort());
            return new ChainTransport("malzmtp",
                    new ZMTPBinding(false, properties, new ZMTPURIMapping(properties)),
                    properties);
        });
    }

    @Test(timeout = 60000)
    public void overHttp() throws Exception {
        theMaximumHolds(PREFIX + "http.", http("none"));
    }

    @Test(timeout = 60000)
    public void overCompressedHttp() throws Exception {
        theMaximumHolds(PREFIX + "http.", http("gzip"));
    }

    @Test(timeout = 60000)
    public void overRmi() throws Exception {
        assertTrue("the sender is told", theMaximumHolds(PREFIX + "rmi.", properties -> {
            properties.put(RMIBinding.RMI_HOSTNAME_PROPERTY, "127.0.0.1");
            return new ChainTransport("rmi", new RMIBinding("rmi", properties), properties);
        }));
    }

    @Test(timeout = 60000)
    public void overFiles() throws Exception {
        final Path directory = Files.createTempDirectory("maxmessagebytes");
        final int[] next = {0};
        theMaximumHolds(FileBinding.PROPERTY_PREFIX, properties -> {
            properties.put(FileBinding.ADDRESS, "node" + next[0]++);
            properties.put(FileBinding.INCOMING_DIRECTORY_NAME, directory.toString());
            properties.put(FileBinding.POLL_INTERVAL, "100");
            return new ChainTransport("malfile", new FileBinding(properties), properties);
        });
        try (Stream<Path> left = Files.list(directory)) {
            assertEquals("files left in the directory", 0, left.count());
        }
        Files.delete(directory);
    }

    private static Factory tcp(final String compression) {
        return properties -> {
            properties.put(PREFIX + "tcpip.host", "127.0.0.1");
            properties.put(PREFIX + "tcpip.port", Integer.toString(freePort()));
            properties.put(PREFIX + "tcpip.compression", compression);
            return new ChainTransport("maltcp", new TCPIPBinding('/', true, properties),
                    properties);
        };
    }

    private static Factory http(final String compression) {
        return properties -> {
            properties.put(PREFIX + "http.host", "127.0.0.1");
            properties.put(PREFIX + "http.port", Integer.toString(freePort()));
            properties.put(PREFIX + "http.compression", compression);
            return new ChainTransport("malhttp", new HTTPBinding('/', false, properties),
                    properties);
        };
    }

    /**
     * Sends messages to a receiver without a maximum and to one with it.
     *
     * @return True if the send of the refused message failed.
     */
    private boolean theMaximumHolds(final String prefix, final Factory factory)
            throws Exception {
        final MALEndpoint sender = endpoint(init(factory.create(new HashMap<>())), "sender", null);

        final BlockingQueue<Integer> all = new LinkedBlockingQueue<>();
        final MALEndpoint unlimited = endpoint(init(factory.create(new HashMap<>())),
                "unlimited", all);
        send(sender, unlimited, BEYOND);
        assertEquals("without a maximum", (Integer) BEYOND, all.poll(20, TimeUnit.SECONDS));

        final Map<String, String> properties = new HashMap<>();
        properties.put(prefix + "maxmessagebytes", MAXIMUM);
        final BlockingQueue<Integer> received = new LinkedBlockingQueue<>();
        final MALEndpoint limited = endpoint(init(factory.create(properties)), "limited", received);
        send(sender, limited, WITHIN);
        assertEquals("within the maximum", (Integer) WITHIN, received.poll(20, TimeUnit.SECONDS));

        boolean failed = false;
        try {
            send(sender, limited, BEYOND);
        } catch (MALTransmitErrorException refused) {
            failed = true;
        }
        assertEquals("received after the longer message", Collections.singleton(SHORT),
                next(sender, limited, received));
        return failed;
    }

    /**
     * Sends short messages until one arrives: a receiver may refuse a message by
     * closing its connection, and what is sent until the sender notices is lost.
     *
     * @return The lengths received, also of a message that a short one overtook.
     */
    private static Set<Integer> next(final MALEndpoint sender, final MALEndpoint receiver,
            final BlockingQueue<Integer> received) throws Exception {
        final Set<Integer> lengths = new HashSet<>();
        for (int i = 0; i < 100 && lengths.isEmpty(); i++) {
            try {
                send(sender, receiver, SHORT);
            } catch (MALTransmitErrorException closing) {
                // The connection was just closed: the next send opens another.
            }
            Thread.sleep(200);
            received.drainTo(lengths);
        }
        Thread.sleep(300);
        received.drainTo(lengths);
        return lengths;
    }

    /**
     * Sends a name of the given length. It compresses to about a hundredth.
     */
    private static void send(final MALEndpoint from, final MALEndpoint to, final int length)
            throws MALException, MALTransmitErrorException {
        from.sendMessage(from.createMessage(new Blob(new byte[0]), to.getURI(), Time.now(),
                InteractionType.SEND, MALSendOperation.SEND_STAGE, 1L,
                new UShort(TestArea.AREA), new UShort(TestArea.SERVICE),
                new UShort(TestArea.PING), new UOctet((short) TestArea.AREA_VERSION), false,
                new NamedValueList(), null, new Identifier("n".repeat(length))));
    }

    /**
     * Creates an endpoint that records the length of each name it receives.
     */
    private static MALEndpoint endpoint(final ChainTransport transport, final String name,
            final BlockingQueue<Integer> received) throws Exception {
        final MALEndpoint endpoint = transport.createEndpoint(name, null, null);
        endpoint.setMessageListener(new Listener(received));
        endpoint.startMessageDelivery();
        return endpoint;
    }

    private ChainTransport init(final ChainTransport transport) throws MALException {
        transport.init();
        transports.add(transport);
        return transport;
    }

    private static int freePort() throws Exception {
        try (ServerSocket probe = new ServerSocket(0)) {
            return probe.getLocalPort();
        }
    }

    private static final class Listener implements MALMessageListener {

        private final BlockingQueue<Integer> received;

        Listener(final BlockingQueue<Integer> received) {
            this.received = received;
        }

        @Override
        public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
            assertNotNull("only the receivers get messages", received);
            try {
                received.add(((Identifier) message.getBody().getBodyElement(0, null))
                        .getValue().length());
            } catch (MALException ex) {
                throw new IllegalStateException(ex);
            }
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

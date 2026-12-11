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

import esa.mo.mal.impl.transport.chain.ChainSettings;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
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
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import org.junit.After;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests reliability over each transport whose messages carry the MAL header
 * supplements: the sequence and the flow survive the binding's encoding of the
 * header, the acknowledgements reach the sender, and each message is delivered
 * once, in order. SPP, whose supplements only the secondary header of CCSDS
 * 524.1-W-2 carries, is tested by
 * {@link esa.mo.mal.transport.spp.SPPOrderingAndReliabilityTest}.
 */
public class ReliabilityOverTransportsTest {

    private static final int COUNT = 20;
    private static final String FIXED_BINARY = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";
    private static final String XML = "esa.mo.mal.encoder.xml.XMLStreamFactory";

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
        for (final String protocol : new String[]{"maltcp", "malzmtp", "rmi", "malfile"}) {
            System.setProperty(MALElementStreamFactory.FACTORY_PROP_NAME_PREFIX + "." + protocol,
                    FIXED_BINARY);
        }
        System.setProperty(MALElementStreamFactory.FACTORY_PROP_NAME_PREFIX + ".malhttp", XML);
    }

    @After
    public void tearDown() throws Exception {
        for (final ChainTransport transport : transports) {
            transport.close();
        }
    }

    @Test(timeout = 60000)
    public void overTcp() throws Exception {
        exchange("org.ccsds.moims.mo.mal.transport.tcpip.", properties -> {
            properties.put("org.ccsds.moims.mo.mal.transport.tcpip.host", "127.0.0.1");
            properties.put("org.ccsds.moims.mo.mal.transport.tcpip.port",
                    Integer.toString(freePort()));
            return init(new ChainTransport("maltcp", new TCPIPBinding('/', true, properties),
                    properties));
        });
    }

    @Test(timeout = 60000)
    public void overZmtp() throws Exception {
        exchange("org.ccsds.moims.mo.mal.transport.zmtp.", properties -> {
            properties.put("org.ccsds.moims.mo.mal.transport.zmtp.localuri",
                    "malzmtp://127.0.0.1:" + freePort());
            return init(new ChainTransport("malzmtp",
                    new ZMTPBinding(false, properties, new ZMTPURIMapping(properties)),
                    properties));
        });
    }

    @Test(timeout = 60000)
    public void overHttp() throws Exception {
        exchange("org.ccsds.moims.mo.mal.transport.http.", properties -> {
            properties.put("org.ccsds.moims.mo.mal.transport.http.host", "127.0.0.1");
            properties.put("org.ccsds.moims.mo.mal.transport.http.port",
                    Integer.toString(freePort()));
            return init(new ChainTransport("malhttp", new HTTPBinding('/', false, properties),
                    properties));
        });
    }

    @Test(timeout = 60000)
    public void overRmi() throws Exception {
        exchange("org.ccsds.moims.mo.mal.transport.rmi.", properties -> {
            properties.put(RMIBinding.RMI_HOSTNAME_PROPERTY, "127.0.0.1");
            return init(new ChainTransport("rmi", new RMIBinding("rmi", properties),
                    properties));
        });
    }

    @Test(timeout = 60000)
    public void overFiles() throws Exception {
        final Path directory = Files.createTempDirectory("reliability");
        final int[] next = {0};
        exchange(FileBinding.PROPERTY_PREFIX, properties -> {
            properties.put(FileBinding.ADDRESS, "node" + next[0]++);
            properties.put(FileBinding.INCOMING_DIRECTORY_NAME, directory.toString());
            properties.put(FileBinding.POLL_INTERVAL, "100");
            return init(new ChainTransport("malfile", new FileBinding(properties), properties));
        });
    }

    /**
     * Sends pings from a consumer to a provider, both with reliability and
     * ordering on, and checks that each arrives once, in order, without the
     * reliability supplements, and that the consumer receives every
     * acknowledgement.
     */
    private void exchange(final String prefix, final Factory factory) throws Exception {
        final ChainTransport provider = factory.create(settings(prefix));
        final ChainTransport consumer = factory.create(settings(prefix));
        final BlockingQueue<MALMessage> received = new LinkedBlockingQueue<>();
        final MALEndpoint providerEndpoint = provider.createEndpoint("provider", null, null);
        providerEndpoint.setMessageListener(new Listener() {
            @Override
            public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
                received.add(message);
            }
        });
        providerEndpoint.startMessageDelivery();
        final MALEndpoint consumerEndpoint = consumer.createEndpoint("consumer", null, null);
        consumerEndpoint.setMessageListener(new Listener());
        consumerEndpoint.startMessageDelivery();

        for (int i = 0; i < COUNT; i++) {
            consumerEndpoint.sendMessage(consumerEndpoint.createMessage(new Blob(new byte[0]),
                    providerEndpoint.getURI(), Time.now(), InteractionType.SEND,
                    MALSendOperation.SEND_STAGE, 1L, new UShort(TestArea.AREA),
                    new UShort(TestArea.SERVICE), new UShort(TestArea.PING),
                    new UOctet((short) TestArea.AREA_VERSION), false, new NamedValueList(), null,
                    new Identifier("ping-" + i)));
        }
        for (int i = 0; i < COUNT; i++) {
            final MALMessage message = received.poll(20, TimeUnit.SECONDS);
            assertNotNull("ping-" + i + " arrives", message);
            assertEquals("ping-" + i,
                    ((Identifier) message.getBody().getBodyElement(0, null)).getValue());
            assertNull(OrderSeq.read(message.getHeader().getSupplements()));
        }
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (consumer.reliability().unacknowledged() > 0 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals("every message is acknowledged", 0,
                consumer.reliability().unacknowledged());
        assertTrue(provider.reliability().acknowledgements() > 0);
        assertEquals(0, consumer.reliability().failures());
        assertEquals(0, received.size());
    }

    private static Map<String, String> settings(final String prefix) {
        final Map<String, String> properties = new HashMap<>();
        properties.put(prefix + ChainSettings.RELIABILITY, "true");
        properties.put(prefix + ChainSettings.ORDERING, "true");
        return properties;
    }

    private ChainTransport init(final ChainTransport transport) throws MALException {
        transport.init();
        transports.add(transport);
        assertNotNull("reliability is on", transport.reliability());
        return transport;
    }

    private static int freePort() throws Exception {
        try (ServerSocket probe = new ServerSocket(0)) {
            return probe.getLocalPort();
        }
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

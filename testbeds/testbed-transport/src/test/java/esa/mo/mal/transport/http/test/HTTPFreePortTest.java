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
import esa.mo.mal.transport.http.api.IContextHandler;
import esa.mo.mal.transport.http.api.IHttpServer;
import esa.mo.mal.transport.http.api.jetty.JettyServer;
import esa.mo.mal.transport.http.connection.JdkServer;
import esa.mo.mal.transport.http.util.HttpApiImplException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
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
import org.junit.After;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests that an HTTP transport without a port in its properties skips the ports
 * that are in use, and that it does not replace a configured one.
 */
public class HTTPFreePortTest {

    private static final String PREFIX = "org.ccsds.moims.mo.mal.transport.http.";
    private static final String ENCODING_PROPERTY
            = "org.ccsds.moims.mo.mal.encoding.protocol.malhttp";
    /** The ports that the servers of this test find in use. */
    private static final List<ServerSocket> HELD = new ArrayList<>();
    private static int portsToHold;

    private final List<ChainTransport> transports = new ArrayList<>();

    @BeforeClass
    public static void setUpClass() throws Exception {
        TestArea.register();
        System.setProperty(ENCODING_PROPERTY,
                "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory");
    }

    @Before
    public void setUp() {
        portsToHold = 0;
    }

    @After
    public void tearDown() throws Exception {
        for (final ChainTransport transport : transports) {
            transport.close();
        }
        for (final ServerSocket socket : HELD) {
            socket.close();
        }
        HELD.clear();
    }

    @Test(timeout = 60000)
    public void aRandomPortInUseIsSkipped() throws Exception {
        final MALEndpoint sender = start(JdkServer.class, null)
                .createEndpoint("sender", null, null);
        for (final Class<?> impl : new Class<?>[]{BusyJdkServer.class, BusyJettyServer.class}) {
            portsToHold += 3;
            final ChainTransport transport = start(impl, null);
            assertEquals(impl.getName(), portsToHold, HELD.size());

            final BlockingQueue<MALMessage> received = new LinkedBlockingQueue<>();
            final MALEndpoint receiver = transport.createEndpoint("receiver", null, null);
            receiver.setMessageListener(new Listener(received));
            receiver.startMessageDelivery();
            for (final ServerSocket socket : HELD) {
                assertNotEquals(impl.getName(), socket.getLocalPort(),
                        java.net.URI.create(receiver.getURI().getValue()).getPort());
            }

            sender.sendMessage(sender.createMessage(new Blob(new byte[0]), receiver.getURI(),
                    Time.now(), InteractionType.SEND, MALSendOperation.SEND_STAGE, 1L,
                    new UShort(TestArea.AREA), new UShort(TestArea.SERVICE),
                    new UShort(TestArea.PING), new UOctet((short) TestArea.AREA_VERSION),
                    false, new NamedValueList(), null, new Identifier("ping")));
            assertNotNull(impl.getName(), received.poll(10, TimeUnit.SECONDS));
        }
    }

    /**
     * Others know the provider by the configured port.
     */
    @Test(timeout = 60000)
    public void aConfiguredPortInUseIsAnError() throws Exception {
        final ServerSocket inUse = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        HELD.add(inUse);
        for (final Class<?> impl : new Class<?>[]{JdkServer.class, JettyServer.class}) {
            try {
                start(impl, Integer.toString(inUse.getLocalPort()));
                fail(impl.getName());
            } catch (MALException expected) {
                // The user has to know that the port is in use
            }
        }
    }

    private ChainTransport start(final Class<?> server, final String port) throws MALException {
        final Map<String, String> properties = new HashMap<>();
        properties.put(PREFIX + "host", "127.0.0.1");
        properties.put(PREFIX + "serverimpl", server.getName());
        if (port != null) {
            properties.put(PREFIX + "port", port);
        }
        final ChainTransport transport = new ChainTransport("malhttp",
                new HTTPBinding('/', false, properties), properties);
        transport.init();
        transports.add(transport);
        return transport;
    }

    /**
     * A server that finds its port in use, until enough ports are held.
     */
    private abstract static class BusyServer implements IHttpServer {

        private final IHttpServer server;

        BusyServer(final IHttpServer server) {
            this.server = server;
        }

        @Override
        public void initServer(final InetSocketAddress address, final boolean useHttps,
                final String keystoreFilename, final String keystorePassword)
                throws HttpApiImplException {
            if (HELD.size() < portsToHold) {
                try {
                    final ServerSocket socket = new ServerSocket();
                    HELD.add(socket);
                    socket.bind(address);
                } catch (IOException ex) {
                    // In use already, by another process of this computer
                }
            }
            server.initServer(address, useHttps, keystoreFilename, keystorePassword);
        }

        @Override
        public void addContextHandler(final IContextHandler contextHandler) {
            server.addContextHandler(contextHandler);
        }

        @Override
        public void startServer() throws HttpApiImplException {
            server.startServer();
        }

        @Override
        public void stopServer() throws HttpApiImplException {
            server.stopServer();
        }
    }

    /**
     * The default server, on a computer with ports in use.
     */
    public static final class BusyJdkServer extends BusyServer {

        /**
         * Constructor. The transport creates the server by its class name.
         */
        public BusyJdkServer() {
            super(new JdkServer());
        }
    }

    /**
     * The server of Jetty, on a computer with ports in use.
     */
    public static final class BusyJettyServer extends BusyServer {

        /**
         * Constructor. The transport creates the server by its class name.
         */
        public BusyJettyServer() {
            super(new JettyServer());
        }
    }

    /**
     * Keeps the messages that arrive.
     */
    private static final class Listener implements MALMessageListener {

        private final BlockingQueue<MALMessage> received;

        Listener(final BlockingQueue<MALMessage> received) {
            this.received = received;
        }

        @Override
        public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
            received.add(message);
        }

        @Override
        public void onMessages(final MALEndpoint endpoint, final MALMessage[] messages) {
            received.addAll(List.of(messages));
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

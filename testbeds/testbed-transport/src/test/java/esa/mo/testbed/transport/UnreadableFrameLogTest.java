/* ----------------------------------------------------------------------------
 * Copyright (C) 2027      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Transport Testbed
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
package esa.mo.testbed.transport;

import esa.mo.mal.impl.transport.ChainTransport;
import esa.mo.mal.transport.file.FileBinding;
import esa.mo.mal.transport.rmi.RMIReceiveInterface;
import esa.mo.mal.transport.spp.SPPBinding;
import esa.mo.mal.transport.spp.SPPConfiguration;
import esa.mo.mal.transport.spp.SPPLinkLayer;
import esa.mo.mal.transport.spp.SPPSourceSequenceCounterSimple;
import esa.mo.mal.transport.spp.SPPURIRepresentationSimple;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.rmi.registry.LocateRegistry;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.ccsds.moims.mo.mal.transport.MALTransport;
import org.ccsds.moims.mo.mal.transport.MALTransportFactory;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;
import org.junit.After;
import static org.junit.Assert.assertEquals;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.zeromq.ZContext;
import org.zeromq.ZMQ;

/**
 * What each transport logs when it receives bytes that are no message: one
 * line, because a peer can send any number of them.
 */
public class UnreadableFrameLogTest {

    private static final String PROPERTY = "org.ccsds.moims.mo.mal.";
    private static final String ENCODING = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";
    private static final int LENGTH = 200;

    @Rule
    public final LogRecorder log = new LogRecorder();
    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();
    private MALTransport transport;

    @After
    public void closeTransport() throws Exception {
        transport.close();
    }

    @Test(timeout = 60000)
    public void overTcpIp() throws Exception {
        final int port = freePort();
        start("maltcp", "tcpip.TCPIPTransportFactoryImpl", Map.of(
                PROPERTY + "transport.tcpip.host", "127.0.0.1",
                PROPERTY + "transport.tcpip.port", Integer.toString(port)));
        final ByteBuffer frame = ByteBuffer.wrap(noMessage());
        frame.putInt(0, LENGTH); // A frame starts with its length

        try (Socket socket = new Socket("127.0.0.1", port)) {
            assertOneLine(() -> socket.getOutputStream().write(frame.array()),
                    "127.0.0.1:" + socket.getLocalPort());
        }
    }

    @Test(timeout = 60000)
    public void overRmi() throws Exception {
        final String uri = start("rmi", "rmi.RMITransportFactoryImpl", new HashMap<String, String>());
        final String port = uri.replaceAll("rmi://[^:]*:([0-9]+)/.*", "$1");
        final RMIReceiveInterface receiver = (RMIReceiveInterface) LocateRegistry
                .getRegistry("127.0.0.1", Integer.parseInt(port)).lookup(port);
        assertOneLine(() -> receiver.receive(noMessage()));
    }

    @Test(timeout = 60000)
    public void overZmtp() throws Exception {
        final String uri = start("malzmtp", "zmtp.ZMTPTransportFactoryImpl", new HashMap<String, String>());
        try (ZContext zmq = new ZContext()) {
            final ZMQ.Socket socket = zmq.createSocket(ZMQ.DEALER);
            socket.connect(uri.replaceAll("malzmtp://([^/]*)/.*", "tcp://$1"));
            assertOneLine(() -> socket.send(noMessage()));
        }
    }

    @Test(timeout = 60000)
    public void overHttp() throws Exception {
        for (final String server : new String[]{"JdkServer", "jetty.JettyServer"}) {
            final int port = freePort();
            start("malhttp", "http.HTTPTransportFactoryImpl", Map.of(
                    PROPERTY + "transport.http.host", "127.0.0.1",
                    PROPERTY + "transport.http.port", Integer.toString(port),
                    PROPERTY + "transport.http.bindingmode", "NoEncoding",
                    PROPERTY + "transport.http.serverimpl", server.startsWith("jetty")
                            ? "esa.mo.mal.transport.http.api.jetty.JettyServer"
                            : "esa.mo.mal.transport.http.connection.JdkServer"));
            assertOneLine(() -> post(port, noMessage()));
            assertOneLine(() -> post(port, new byte[LENGTH]));
            transport.close();
        }
    }

    @Test(timeout = 60000)
    public void overHttpWithATextInsteadOfANumber() throws Exception {
        final int port = freePort();
        start("malhttp", "http.HTTPTransportFactoryImpl", Map.of(
                PROPERTY + "transport.http.host", "127.0.0.1",
                PROPERTY + "transport.http.port", Integer.toString(port),
                PROPERTY + "transport.http.bindingmode", "RequestResponse"));
        final byte[] request = ("POST /provider HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 0\r\n"
                + "X-MAL-Authentication-Id: 00\r\nReferer: malhttp://127.0.0.1:1/peer\r\n"
                + "X-MAL-Interaction-Type: SEND\r\nX-MAL-Transaction-Id: one\r\n\r\n").getBytes("US-ASCII");

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port));
            assertEquals("The lines in the log", 1,
                    log.linesAfter(() -> socket.getOutputStream().write(request), "one"));
        }
    }

    @Test(timeout = 60000)
    public void inAFile() throws Exception {
        final Path directory = folder.getRoot().toPath();
        start("malfile", "file.FileTransportFactoryImpl", Map.of(
                FileBinding.ADDRESS, "provider", FileBinding.POLL_INTERVAL, "100",
                FileBinding.INCOMING_DIRECTORY_NAME, directory.toString(),
                FileBinding.OUTGOING_DIRECTORY_NAME, directory.toString()));
        final Path unfinished = directory.resolve("unfinished");
        Files.write(unfinished, noMessage());
        assertOneLine(() -> Files.move(unfinished, directory.resolve("CCSDS_FILE_TRANSPORT_provider#peer#1.msg")),
                "peer");
    }

    @Test(timeout = 60000)
    public void overSpp() throws Exception {
        System.setProperty(MALElementStreamFactory.FACTORY_PROP_NAME_PREFIX + ".malspp", ENCODING);
        final PacketReceiver packets = new PacketReceiver();
        final ChainTransport spp = new ChainTransport("malspp", new SPPBinding(
                new SPPConfiguration(true, 60000, true, true, false, true, false, false, false, true),
                new SPPURIRepresentationSimple(), new SPPSourceSequenceCounterSimple(), ":", '/', '@',
                false, new HashMap<String, String>(), packets), new HashMap<String, String>());
        transport = spp;
        spp.init();
        assertOneLine(() -> packets.sink.onFrame(packets, ByteBuffer.wrap(noMessage())));
    }

    // ------------------------------------------------------------ helpers

    private void assertOneLine(final LogRecorder.Action action, final String... texts) throws Exception {
        assertEquals("The lines in the log", 1, log.linesAfter(action, texts));
        assertEquals("What the line says: " + log.lastMessage(), true,
                log.lastMessage().startsWith("A message") && log.lastMessage().contains(" could not be read: "));
    }

    private static byte[] noMessage() {
        final byte[] bytes = new byte[LENGTH];
        Arrays.fill(bytes, (byte) 0xFF);
        return bytes;
    }

    /**
     * Starts a transport with one endpoint.
     *
     * @return The URI of the endpoint.
     */
    private String start(final String protocol, final String factory,
            final Map<String, String> properties) throws Exception {
        System.setProperty(PROPERTY + "transport.protocol." + protocol, "esa.mo.mal.transport." + factory);
        System.setProperty(MALElementStreamFactory.FACTORY_PROP_NAME_PREFIX + "." + protocol, ENCODING);
        transport = MALTransportFactory.newFactory(protocol).createTransport(properties);
        final MALEndpoint endpoint = transport.createEndpoint("provider", null, null);
        endpoint.setMessageListener(new Ignore());
        endpoint.startMessageDelivery();
        return endpoint.getURI().getValue();
    }

    private static void post(final int port, final byte[] body) throws IOException {
        final HttpURLConnection connection = (HttpURLConnection) new java.net.URL(
                "http://127.0.0.1:" + port + "/provider").openConnection();
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.getOutputStream().write(body);
        connection.getOutputStream().close();
        connection.getResponseCode();
        connection.disconnect();
    }

    private static int freePort() throws IOException {
        try (ServerSocket probe = new ServerSocket(0)) {
            return probe.getLocalPort();
        }
    }

    /**
     * The link of an SPP transport that receives the packets of the test.
     */
    private static final class PacketReceiver implements SPPLinkLayer, LinkDriver, Link {

        private InboundSink sink;

        @Override
        public LinkDriver createLinkDriver() {
            return this;
        }

        @Override
        public String address() {
            return "247";
        }

        @Override
        public String protocol() {
            return "packets";
        }

        @Override
        public CapabilitySet capabilities() {
            return CapabilitySet.of(Capability.FRAMED);
        }

        @Override
        public Link connect(final URI remote, final Map<String, ?> properties) {
            return this;
        }

        @Override
        public void listen(final InboundSink inboundSink) {
            sink = inboundSink;
        }

        @Override
        public void send(final ByteBuffer frame) {
        }

        @Override
        public URI remote() {
            return new URI("packets");
        }

        @Override
        public void close() {
        }
    }

    private static final class Ignore implements MALMessageListener {

        @Override
        public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
        }

        @Override
        public void onMessages(final MALEndpoint endpoint, final MALMessage[] messages) {
        }

        @Override
        public void onInternalError(final MALEndpoint endpoint, final Throwable error) {
        }

        @Override
        public void onTransmitError(final MALEndpoint endpoint, final MALMessageHeader header,
                final MOErrorException error, final Map qos) {
        }
    }
}

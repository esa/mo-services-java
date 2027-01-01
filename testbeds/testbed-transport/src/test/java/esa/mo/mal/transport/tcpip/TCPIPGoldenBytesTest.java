/* ----------------------------------------------------------------------------
 * Copyright (C) 2014      European Space Agency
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

import esa.mo.mal.impl.transport.BodyEncoding;
import esa.mo.mal.impl.transport.ChainChannel;
import esa.mo.mal.impl.transport.ChainTransport;
import esa.mo.mal.impl.transport.TransportAddressing;
import esa.mo.mal.impl.transport.TransportContext;
import esa.mo.mal.impl.transport.TransportMessage;
import esa.mo.mal.impl.transport.body.LazyMessageBody;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MALSubmitOperation;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;
import org.ccsds.moims.mo.mal.transport.chain.Priority;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Wire-compatibility tests for the TCP binding.
 *
 * <ol>
 * <li><b>Byte transparency.</b> For representative messages, the bytes the
 * transport puts on a real socket equal the binding's encoding of the message
 * ({@code TCPIPMessage.encodeMessage}), which the released transport wrote
 * verbatim. This proves the send path — chain, egress, link framing — alters
 * nothing.</li>
 * <li><b>Frozen encoding.</b> (1) compares with the current encoder, so it
 * cannot catch a change to the encoding itself. A few messages are therefore
 * pinned to the hex the 15.1 encoder produces; any change to the header or body
 * encoding fails here.</li>
 * <li><b>Decoding.</b> The transport decodes the binding's bytes received on a
 * real socket, including addresses the header omits and the receiver must take
 * from the connection.</li>
 * </ol>
 */
public class TCPIPGoldenBytesTest {

    private static final int AREA = TestArea.AREA;
    private static final int AREA_VERSION = TestArea.AREA_VERSION;
    private static final int SERVICE = TestArea.SERVICE;
    private static final int PING = TestArea.PING;
    private static final int SUBMIT = TestArea.SUBMIT;
    private static final int REQUEST = TestArea.REQUEST;
    private static final String FROM = "maltcp://10.0.0.1:1024/consumer";
    private static final String TO = "maltcp://10.0.0.2:2048/provider";
    private static final String FIXED_BINARY = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";
    private static final String ENCODING_PROPERTY = "org.ccsds.moims.mo.mal.encoding.protocol.maltcp";

    private static MALElementStreamFactory factory;

    @BeforeClass
    public static void registerTestArea() throws MALException {
        TestArea.register();
        factory = MALElementStreamFactory.newFactoryForClass(FIXED_BINARY, null);
        // The transports select their body encoding through a system property,
        // as in a deployment (MALElementStreamFactory.newFactory).
        System.setProperty(ENCODING_PROPERTY, FIXED_BINARY);
    }

    /**
     * A representative message. Each call builds a fresh, independent instance
     * (its own header and supplements list), so a message encoded on one path is
     * never the object encoded on the other.
     */
    private static TCPIPMessage message(final String name) throws MALException {
        return message(name, TO);
    }

    /**
     * A representative message addressed to the given URI.
     */
    private static TCPIPMessage message(final String name, final String to) throws MALException {
        final NamedValueList supplements = new NamedValueList();
        switch (name) {
            case "send":
                return build(supplements, to, "consumer", "provider", null, new Blob(),
                        InteractionType.SEND, null, 1L, PING, false, new Identifier("hello"));
            case "submit":
                return build(supplements, to, "consumer", "provider", new Time(1700000000123L),
                        new Blob(new byte[]{1, 2, 3}), InteractionType.SUBMIT,
                        MALSubmitOperation.SUBMIT_STAGE, 0x0102030405060708L, SUBMIT, false,
                        new UInteger(42));
            case "request":
                return build(supplements, to, "consumer", "provider", null, new Blob(),
                        InteractionType.REQUEST, MALRequestOperation.REQUEST_STAGE, 77L, REQUEST,
                        false, new Identifier("q"), new UInteger(7));
            case "response":
                return build(supplements, to, "provider", "consumer", null, new Blob(),
                        InteractionType.REQUEST, MALRequestOperation.REQUEST_RESPONSE_STAGE, 77L,
                        REQUEST, false, new Identifier("answer"));
            case "error":
                return build(supplements, to, "provider", "consumer", null, new Blob(),
                        InteractionType.REQUEST, MALRequestOperation.REQUEST_RESPONSE_STAGE, 78L,
                        REQUEST, true, new UInteger(MALHelper._INTERNAL_ERROR_NUMBER), null);
            case "supplements":
                Priority.write(supplements, Priority.HIGH);
                OrderSeq.write(supplements, new UShort(65535));
                return build(supplements, to, "consumer", "provider", null, new Blob(),
                        InteractionType.SEND, null, 2L, PING, false, new Identifier("x"));
            case "nullBody":
                return build(supplements, to, "consumer", "provider", null, new Blob(),
                        InteractionType.SEND, null, 3L, PING, false, (Object) null);
            case "impliedAddresses":
                // No service names: the header omits from/to, and the receiver
                // must take both from the connection.
                return build(supplements, to, "", "", null, new Blob(),
                        InteractionType.SEND, null, 4L, PING, false, new Identifier("implied"));
            default:
                throw new IllegalArgumentException(name);
        }
    }

    private static final String[] CASES = {"send", "submit", "request", "response", "error",
        "supplements", "nullBody", "impliedAddresses"};

    private static TCPIPMessage build(final NamedValueList supplements, final String to,
            final String serviceFrom,
            final String serviceTo, final Time timestamp, final Blob auth,
            final InteractionType type, final UOctet stage, final long transactionId,
            final int operation, final boolean isError, final Object... body) throws MALException {
        final TCPIPMessageHeader header = new TCPIPMessageHeader(new Identifier(FROM), serviceFrom,
                auth, new Identifier(to), serviceTo, timestamp, type, stage, transactionId,
                new UShort(AREA), new UShort(SERVICE), new UShort(operation),
                new UOctet(AREA_VERSION), isError, supplements);
        header.setEncodingId((short) BodyEncoding.FIXED_BINARY.getId());
        final LazyMessageBody lazy = LazyMessageBody.createMessageBody(header, factory, body);
        return new TCPIPMessage(header, lazy, factory, null);
    }

    /**
     * The binding's encoding of a message, which the released TCP/IP transport
     * wrote to the socket verbatim.
     */
    private static byte[] existingTransportBytes(final TCPIPMessage message) throws MALException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        message.encodeMessage(factory, out);
        return out.toByteArray();
    }

    // ------------------------------------------------------------- tests

    @Test(timeout = 60000)
    public void theTransportPutsTheBindingBytesOnTheWire() throws Exception {
        final List<byte[]> captured = new CopyOnWriteArrayList<byte[]>();
        final CountDownLatch done = new CountDownLatch(CASES.length);
        final TCPIPLinkDriver capture = TCPIPLinkDriver.server(new InetSocketAddress("127.0.0.1", 0));
        capture.listen((source, frame) -> {
            final byte[] b = new byte[frame.remaining()];
            frame.duplicate().get(b);
            captured.add(b);
            done.countDown();
        });
        final String to = "maltcp://127.0.0.1:" + capture.localPort() + "/provider";
        final Map<String, String> senderProperties = new HashMap<String, String>();
        final ChainTransport sender = new ChainTransport("maltcp",
                new TCPIPBinding('/', true, senderProperties), senderProperties);
        sender.init();
        try {
            // One at a time: the "supplements" case is HIGH priority and would
            // otherwise (correctly) overtake NORMAL frames still queued in the
            // egress, while these checks pair frames with cases by position.
            for (final String c : CASES) {
                sender.sendMessage(message(c, to));
            }
            assertTrue("not every frame was captured", done.await(30, TimeUnit.SECONDS));
        } finally {
            sender.close();
            capture.close();
        }
        for (int i = 0; i < CASES.length; i++) {
            assertArrayEquals("wire bytes differ for '" + CASES[i] + "'",
                    existingTransportBytes(message(CASES[i], to)), captured.get(i));
        }
    }

    /**
     * Encoding pinned to the 15.1 encoder's output. If this fails, the bytes on
     * the wire have changed: that is a wire-compatibility break, not a test to
     * update casually.
     */
    @Test
    public void encodingIsFrozen() throws Exception {
        assertEquals(GOLDEN_SEND, hex(existingTransportBytes(message("send"))));
        assertEquals(GOLDEN_SUBMIT, hex(existingTransportBytes(message("submit"))));
        assertEquals(GOLDEN_ERROR, hex(existingTransportBytes(message("error"))));
        assertEquals(GOLDEN_SUPPLEMENTS, hex(existingTransportBytes(message("supplements"))));
    }

    @Test(timeout = 60000)
    public void theTransportDecodesTheBindingBytes() throws Exception {
        final int port;
        try (ServerSocket probe = new ServerSocket(0)) {
            port = probe.getLocalPort();
        }
        final List<TransportMessage> decoded = new CopyOnWriteArrayList<TransportMessage>();
        final CountDownLatch done = new CountDownLatch(CASES.length);
        final Map<String, String> props = new HashMap<String, String>();
        props.put("org.ccsds.moims.mo.mal.transport.tcpip.host", "127.0.0.1");
        props.put("org.ccsds.moims.mo.mal.transport.tcpip.port", Integer.toString(port));
        // The binding, opened with a context that records each message it
        // receives and passes everything else to a transport.
        final TCPIPBinding binding = new TCPIPBinding('/', true, props);
        final ChainTransport receiver = new ChainTransport("maltcp", binding, props);
        binding.open(new RecordingContext(receiver) {
            @Override
            public void receive(final ChainChannel source, final TransportMessage message) {
                decoded.add(message);
                done.countDown();
            }
        });
        binding.start();
        final int clientPort;
        try (Socket socket = new Socket("127.0.0.1", port)) {
            clientPort = socket.getLocalPort();
            final OutputStream out = socket.getOutputStream();
            for (final String c : CASES) {
                out.write(existingTransportBytes(message(c)));
            }
            out.flush();
            assertTrue("not every message was decoded", done.await(30, TimeUnit.SECONDS));
        } finally {
            receiver.close();
        }

        for (int i = 0; i < CASES.length; i++) {
            final String c = CASES[i];
            final MALMessageHeader expected = message(c).getHeader();
            final MALMessageHeader actual = decoded.get(i).getHeader();
            if ("impliedAddresses".equals(c)) {
                // Omitted from the header: taken from the connection, the sender
                // being its peer and the receiver its local end.
                assertEquals("maltcp://127.0.0.1:" + clientPort + "/", actual.getFrom().getValue());
                assertEquals("maltcp://127.0.0.1:" + port + "/", actual.getTo().getValue());
            } else {
                assertEquals(c + " from", expected.getFrom(), actual.getFrom());
                assertEquals(c + " to", expected.getTo(), actual.getTo());
            }
            assertEquals(c + " type", expected.getInteractionType(), actual.getInteractionType());
            assertEquals(c + " transaction", expected.getTransactionId(), actual.getTransactionId());
            assertEquals(c + " area", expected.getServiceArea(), actual.getServiceArea());
            assertEquals(c + " service", expected.getService(), actual.getService());
            assertEquals(c + " operation", expected.getOperation(), actual.getOperation());
            assertEquals(c + " error", expected.getIsErrorMessage(), actual.getIsErrorMessage());
            assertEquals(c + " timestamp", expected.getTimestamp(), actual.getTimestamp());
            assertEquals(c + " priority", Priority.read(expected.getSupplements()),
                    Priority.read(actual.getSupplements()));
            assertEquals(c + " orderSeq", OrderSeq.read(expected.getSupplements()),
                    OrderSeq.read(actual.getSupplements()));
            final int count = expected.getIsErrorMessage() ? 1
                    : message(c).getBody().getElementCount();
            for (int e = 0; e < count; e++) {
                assertEquals(c + " body element " + e,
                        message(c).getBody().getBodyElement(e, null),
                        decoded.get(i).getBody().getBodyElement(e, null));
            }
        }
    }

    // ------------------------------------------------------------ golden

    // Captured from the 15.1 encoder (TCPIPMessage.encodeMessage, fixed binary
    // body) with -Dgolden.print=true. See encodingIsFrozen. The "send" frame was
    // checked field by field against the binding's header layout: length 0x6b,
    // version/SDU 0x20, area 0x1092, service 1, op 1, area version 1, parts
    // 0x11, transaction 1, flags 0xc0 (both URIs), encoding 0, no supplements,
    // two 31-byte URIs, then the body "hello". In "supplements", priority (UOctet
    // 0xc0 = HIGH) and orderSeq (UShort 0xffff) ride the header supplements.
    private static final String GOLDEN_SEND = "0000006b2010920001000101110000000000000001c000000000000000001f6d"
            + "616c7463703a2f2f31302e302e302e313a313032342f636f6e73756d65720000"
            + "001f6d616c7463703a2f2f31302e302e302e323a323034382f70726f76696465"
            + "72010000000568656c6c6f";
    private static final String GOLDEN_SUBMIT = "000000732110920001000201110102030405060708d100000000000000001f6d"
            + "616c7463703a2f2f31302e302e302e313a313032342f636f6e73756d65720000"
            + "001f6d616c7463703a2f2f31302e302e302e323a323034382f70726f76696465"
            + "725dfa04c4b47b00000003010203010000002a";
    private static final String GOLDEN_ERROR = "00000066241092000100030191000000000000004ec000000000000000001f6d"
            + "616c7463703a2f2f31302e302e302e313a313032342f636f6e73756d65720000"
            + "001f6d616c7463703a2f2f31302e302e302e323a323034382f70726f76696465"
            + "720001000e00";
    private static final String GOLDEN_SUPPLEMENTS = "000000862010920001000101110000000000000002c000000000020000000870"
            + "72696f726974790108c0000000086f72646572536571010affff0000001f6d61"
            + "6c7463703a2f2f31302e302e302e313a313032342f636f6e73756d6572000000"
            + "1f6d616c7463703a2f2f31302e302e302e323a323034382f70726f7669646572"
            + "010000000178";

    static String hex(final byte[] bytes) {
        final StringBuilder sb = new StringBuilder();
        for (final byte b : bytes) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    /**
     * Prints the current encoding of the pinned cases, for (re)capturing the
     * golden values deliberately: run with -Dgolden.print=true.
     */
    @Test
    public void printGoldenWhenAsked() throws Exception {
        if (!Boolean.getBoolean("golden.print")) {
            return;
        }
        final List<String> lines = new ArrayList<String>();
        for (final String c : new String[]{"send", "submit", "error", "supplements"}) {
            lines.add(c + "=" + hex(existingTransportBytes(message(c))));
        }
        for (final String line : lines) {
            System.out.println("GOLDEN " + line);
        }
        // Echo the framing check too, so a capture is never taken from a
        // malformed frame.
        for (final String c : CASES) {
            final byte[] b = existingTransportBytes(message(c));
            assertEquals(c + " length field", b.length, ByteBuffer.wrap(b).getInt());
        }
    }

    /**
     * A transport context that passes every call to a transport; a test
     * overrides the calls it records.
     */
    private static class RecordingContext implements TransportContext {

        private final ChainTransport transport;

        RecordingContext(final ChainTransport transport) {
            this.transport = transport;
        }

        @Override
        public Map getProperties() {
            return transport.getProperties();
        }

        @Override
        public TransportAddressing getAddressing() {
            return transport.getAddressing();
        }

        @Override
        public String getRoutingPart(final String uriValue) {
            return transport.getRoutingPart(uriValue);
        }

        @Override
        public MALElementStreamFactory getStreamFactory() {
            return transport.getStreamFactory();
        }

        @Override
        public BodyEncoding getBodyEncoding() {
            return transport.getBodyEncoding();
        }

        @Override
        public MALElementStreamFactory getStreamFactory(final BodyEncoding encoding)
                throws MALException {
            return transport.getStreamFactory(encoding);
        }

        @Override
        public MALElementStreamFactory getStreamFactory(final MALMessageHeader header,
                final Object replyHandle, final int encodingId) throws MALException {
            return transport.getStreamFactory(header, replyHandle, encodingId);
        }

        @Override
        public void receive(final ChainChannel source, final TransportMessage message) {
            transport.receive(source, message);
        }

        @Override
        public void sendMessage(final TransportMessage message) throws MALTransmitErrorException {
            transport.sendMessage(message);
        }

        @Override
        public void returnError(final MALMessageHeader header, final Object replyHandle,
                final UInteger errorNumber, final String text) throws MALException {
            transport.returnError(header, replyHandle, errorNumber, text);
        }

        @Override
        public void transmitError(final MALMessageHeader header, final UInteger errorNumber,
                final String text) {
            transport.transmitError(header, errorNumber, text);
        }

        @Override
        public void closeConnection(final String remoteRootURI, final ChainChannel channel) {
            transport.closeConnection(remoteRootURI, channel);
        }

        @Override
        public void communicationError(final String remoteRootURI, final ChainChannel channel) {
            transport.communicationError(remoteRootURI, channel);
        }
    }
}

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

import esa.mo.mal.impl.transport.ChainTransport;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import esa.mo.mal.impl.transport.TransportMessage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * In chain mode the transport's chain encodes each message, with the
 * transport's own encoder, below the stages that work on the message: the
 * bytes on the wire are the encoder's, unchanged, and with ordering on each
 * message of a flow carries the next order sequence.
 */
public class TCPIPChainEncodingTest {

    private static final String ENCODING_PROPERTY = "org.ccsds.moims.mo.mal.encoding.protocol.maltcp";
    private static final String FIXED_BINARY = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";
    private static final int MESSAGES = 3;

    @BeforeClass
    public static void registerTestArea() throws MALException {
        TestArea.register();
        System.setProperty(ENCODING_PROPERTY, FIXED_BINARY);
    }

    private static ChainTransport transport(final int serverPort, final boolean ordering)
            throws MALException {
        final Map<String, String> props = new HashMap<>();
        if (serverPort > 0) {
            props.put("org.ccsds.moims.mo.mal.transport.tcpip.host", "127.0.0.1");
            props.put("org.ccsds.moims.mo.mal.transport.tcpip.port", Integer.toString(serverPort));
        }
        if (ordering) {
            props.put(TCPIPBinding.PROPERTY_ORDERING, "true");
        }
        final ChainTransport transport = new ChainTransport("maltcp",
                new TCPIPBinding('/', true, props), props);
        transport.init();
        return transport;
    }

    private static MALMessage ping(final MALEndpoint from, final URI to, final int i)
            throws MALException {
        return from.createMessage(new Blob(), to, new Time(1700000000000L + i), InteractionType.SEND,
                null, (long) i, new UShort(TestArea.AREA), new UShort(TestArea.SERVICE),
                new UShort(TestArea.PING), new UOctet(TestArea.AREA_VERSION), false,
                new NamedValueList(), null, new Identifier("ping-" + i));
    }

    @Test(timeout = 60000)
    public void theWireCarriesTheEncodersBytes() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            final URI to = new URI("maltcp://127.0.0.1:" + server.getLocalPort() + "/peer");
            final ChainTransport sender = transport(-1, false);
            try {
                final MALEndpoint ep = sender.createEndpoint("sender", null, null);
                final List<MALMessage> sent = new ArrayList<>();
                for (int i = 0; i < MESSAGES; i++) {
                    final MALMessage msg = ping(ep, to, i);
                    ep.sendMessage(msg);
                    sent.add(msg);
                }
                final String root = "maltcp://127.0.0.1:" + server.getLocalPort();
                final ByteArrayOutputStream expected = new ByteArrayOutputStream();
                for (final MALMessage msg : sent) {
                    final TCPIPBinding binding = (TCPIPBinding) sender.getBinding();
                    expected.write(binding.encode(root, to.getValue(), root, (TransportMessage) msg));
                }
                try (Socket peer = server.accept()) {
                    peer.setSoTimeout(10000);
                    final byte[] received = new byte[expected.size()];
                    final InputStream in = peer.getInputStream();
                    int read = 0;
                    while (read < received.length) {
                        final int n = in.read(received, read, received.length - read);
                        assertTrue("connection closed early", n > 0);
                        read += n;
                    }
                    assertArrayEquals(expected.toByteArray(), received);
                }
            } finally {
                sender.close();
            }
        }
    }

    @Test(timeout = 60000)
    public void withOrderingEachMessageOfAFlowCarriesTheNextSequence() throws Exception {
        for (final boolean ordering : new boolean[]{false, true}) {
            final int port;
            try (ServerSocket probe = new ServerSocket(0)) {
                port = probe.getLocalPort();
            }
            final ChainTransport receiver = transport(port, false);
            final ChainTransport sender = transport(-1, ordering);
            try {
                final BlockingQueue<MALMessage> received = new LinkedBlockingQueue<>();
                final MALEndpoint in = receiver.createEndpoint("receiver", null, null);
                in.setMessageListener(new MALMessageListener() {
                    @Override
                    public void onMessage(final MALEndpoint ep, final MALMessage msg) {
                        received.add(msg);
                    }

                    @Override
                    public void onMessages(final MALEndpoint ep, final MALMessage[] msgs) {
                        for (final MALMessage m : msgs) {
                            received.add(m);
                        }
                    }

                    @Override
                    public void onInternalError(final MALEndpoint ep, final Throwable err) {
                    }

                    @Override
                    public void onTransmitError(final MALEndpoint ep,
                            final MALMessageHeader header, final MOErrorException err,
                            final Map qos) {
                    }
                });
                in.startMessageDelivery();
                final MALEndpoint out = sender.createEndpoint("sender", null, null);
                for (int i = 0; i < MESSAGES; i++) {
                    final MALMessage sent = ping(out, in.getURI(), i);
                    out.sendMessage(sent);
                    assertNull("the sender's own message does not show the sequence",
                            OrderSeq.read(sent.getHeader().getSupplements()));
                }
                // Each message is its own transaction, and the MAL dispatches
                // transactions in parallel: a message is matched to its
                // sequence by its body, not by its arrival position.
                for (int n = 0; n < MESSAGES; n++) {
                    final MALMessage msg = received.poll(10, TimeUnit.SECONDS);
                    assertTrue("message " + n + " arrived", msg != null);
                    final String name = ((Identifier) msg.getBody().getBodyElement(0, null)).getValue();
                    final int i = Integer.parseInt(name.substring("ping-".length()));
                    final UShort seq = OrderSeq.read(msg.getHeader().getSupplements());
                    if (ordering) {
                        assertEquals("order sequence of message " + i, i, seq.getValue());
                    } else {
                        assertNull("no order sequence without ordering", seq);
                    }
                }
            } finally {
                sender.close();
                receiver.close();
            }
        }
    }
}

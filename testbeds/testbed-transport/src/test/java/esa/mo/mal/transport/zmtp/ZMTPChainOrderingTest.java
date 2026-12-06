/* ----------------------------------------------------------------------------
 * Copyright (C) 2014      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO ZMTP Transport Framework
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
package esa.mo.mal.transport.zmtp;

import esa.mo.mal.impl.transport.ChainTransport;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.net.ServerSocket;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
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
 * Ordering over ZMTP chain mode, where every incoming message shares one
 * receiving chain: messages are decoded in the chain, so the receiving
 * ordering stage sees their sequence; and when the sender restarts (its
 * sequence starts again at 0) the receiver resumes after the reorder timeout
 * instead of holding the flow for ever.
 */
public class ZMTPChainOrderingTest {

    private static final String ENCODING_PROPERTY = "org.ccsds.moims.mo.mal.encoding.protocol.malzmtp";
    private static final String FIXED_BINARY = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";
    private static final int MESSAGES = 3;
    private static final long REORDER_TIMEOUT_MILLIS = 300;

    private final List<MALMessage> received = new CopyOnWriteArrayList<>();

    @BeforeClass
    public static void registerTestArea() throws MALException {
        TestArea.register();
        System.setProperty(ENCODING_PROPERTY, FIXED_BINARY);
    }

    private static int freePort() throws Exception {
        try (ServerSocket probe = new ServerSocket(0)) {
            return probe.getLocalPort();
        }
    }

    private static ChainTransport transport(final int port, final long reorderTimeoutMillis)
            throws MALException {
        final Map<String, String> props = new HashMap<>();
        props.put(ZMTPBinding.LOCAL_URI_PROPERTY_KEY, "malzmtp://127.0.0.1:" + port);
        props.put(ZMTPBinding.PROPERTY_ORDERING, "true");
        props.put("org.ccsds.moims.mo.mal.transport.zmtp.reordertimeout",
                Long.toString(reorderTimeoutMillis));
        final ChainTransport transport = new ChainTransport("malzmtp",
                new ZMTPBinding(false, props, new ZMTPURIMapping(props)), props);
        transport.init();
        return transport;
    }

    private static MALMessage ping(final MALEndpoint from, final URI to, final String name)
            throws MALException {
        return from.createMessage(new Blob(new byte[0]), to, Time.now(), InteractionType.SEND, null, 1L,
                new UShort(TestArea.AREA), new UShort(TestArea.SERVICE), new UShort(TestArea.PING),
                new UOctet(TestArea.AREA_VERSION), false, new NamedValueList(), null,
                new Identifier(name));
    }

    private void awaitReceived(final int count, final long millis) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + millis;
        while (received.size() < count && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
    }

    private void sendFrom(final int port, final URI to, final String prefix) throws Exception {
        final ChainTransport sender = transport(port, REORDER_TIMEOUT_MILLIS);
        try {
            final MALEndpoint out = sender.createEndpoint("sender", null, null);
            for (int i = 0; i < MESSAGES; i++) {
                out.sendMessage(ping(out, to, prefix + i));
            }
            // Let the messages leave before the sender closes.
            awaitReceived(received.size() + MESSAGES, 2000);
        } finally {
            sender.close();
        }
    }

    @Test(timeout = 60000)
    public void aRestartedSenderIsDeliveredAfterTheReorderTimeout() throws Exception {
        final ChainTransport receiver = transport(freePort(), REORDER_TIMEOUT_MILLIS);
        try {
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
                public void onTransmitError(final MALEndpoint ep, final MALMessageHeader header,
                        final MOErrorException err, final Map qos) {
                }
            });
            in.startMessageDelivery();

            final int senderPort = freePort();
            sendFrom(senderPort, in.getURI(), "first-");
            assertEquals("first sender's messages", MESSAGES, received.size());
            for (int i = 0; i < MESSAGES; i++) {
                assertNull("the receiving ordering stage removes the sequence",
                        OrderSeq.read(received.get(i).getHeader().getSupplements()));
            }

            // The same sender again, restarted: its sequence starts at 0 again.
            sendFrom(senderPort, in.getURI(), "second-");
            awaitReceived(2 * MESSAGES, 10000);
            assertEquals("the restarted sender's messages arrive", 2 * MESSAGES, received.size());
            for (int i = 0; i < MESSAGES; i++) {
                assertEquals("second-" + i,
                        received.get(MESSAGES + i).getBody().getBodyElement(0, null).toString());
            }
        } finally {
            receiver.close();
        }
    }
}

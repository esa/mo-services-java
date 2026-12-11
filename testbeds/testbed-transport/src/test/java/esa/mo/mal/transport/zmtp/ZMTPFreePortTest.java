/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import esa.mo.mal.impl.transport.ChainTransport;
import java.io.IOException;
import java.net.ServerSocket;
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
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.junit.After;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * A ZMTP transport without a local URI binds a free port when it opens: two
 * such transports get distinct ports and exchange messages, and a port in use
 * is skipped rather than failing the transport.
 */
public class ZMTPFreePortTest {

    private static final String ENCODING_PROPERTY = "org.ccsds.moims.mo.mal.encoding.protocol.malzmtp";
    private static final String FIXED_BINARY = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";

    private final List<ChainTransport> transports = new ArrayList<>();
    private final List<ServerSocket> held = new ArrayList<>();

    @BeforeClass
    public static void registerTestArea() throws MALException {
        TestArea.register();
        System.setProperty(ENCODING_PROPERTY, FIXED_BINARY);
    }

    @After
    public void tearDown() throws Exception {
        for (final ChainTransport transport : transports) {
            transport.close();
        }
        for (final ServerSocket socket : held) {
            socket.close();
        }
    }

    private ChainTransport transportWithoutLocalUri() throws MALException {
        final Map<String, String> properties = new HashMap<>();
        final ChainTransport transport = new ChainTransport("malzmtp",
                new ZMTPBinding(false, properties, new ZMTPURIMapping(properties)), properties);
        transport.init();
        transports.add(transport);
        return transport;
    }

    private static int portOf(final MALEndpoint endpoint) {
        return java.net.URI.create(endpoint.getURI().getValue()).getPort();
    }

    /**
     * A receiving endpoint and the messages it receives.
     */
    private static final class Receiver {

        final MALEndpoint endpoint;
        final BlockingQueue<MALMessage> received = new LinkedBlockingQueue<>();

        Receiver(final ChainTransport transport) throws MALException {
            endpoint = transport.createEndpoint("receiver", null, null);
            endpoint.setMessageListener(new MALMessageListener() {
                @Override
                public void onMessage(final MALEndpoint ep, final MALMessage msg) {
                    received.add(msg);
                }

                @Override
                public void onMessages(final MALEndpoint ep, final MALMessage[] msgs) {
                    for (final MALMessage msg : msgs) {
                        received.add(msg);
                    }
                }

                @Override
                public void onInternalError(final MALEndpoint ep, final Throwable err) {
                    // not expected
                }

                @Override
                public void onTransmitError(final MALEndpoint ep, final MALMessageHeader header,
                        final MOErrorException err, final Map qosMap) {
                    // not expected
                }
            });
            endpoint.startMessageDelivery();
        }
    }

    private static void ping(final ChainTransport from, final MALEndpoint to) throws Exception {
        final MALEndpoint sender = from.createEndpoint("sender", null, null);
        sender.sendMessage(sender.createMessage(new Blob(new byte[0]), to.getURI(), Time.now(),
                InteractionType.SEND, null, 1L, new UShort(TestArea.AREA),
                new UShort(TestArea.SERVICE), new UShort(TestArea.PING),
                new UOctet(TestArea.AREA_VERSION), false, new NamedValueList(), null,
                new Identifier("ping")));
    }

    @Test(timeout = 60000)
    public void transportsWithoutALocalUriBindDistinctFreePorts() throws Exception {
        final ChainTransport first = transportWithoutLocalUri();
        final ChainTransport second = transportWithoutLocalUri();
        final Receiver receiver = new Receiver(second);
        final int port = portOf(receiver.endpoint);
        assertTrue("a port is bound: " + receiver.endpoint.getURI(), port > 0);
        assertNotEquals(port, portOf(new Receiver(first).endpoint));

        ping(first, receiver.endpoint);
        final MALMessage message = receiver.received.poll(10, TimeUnit.SECONDS);
        assertNotNull("the message arrives at the port bound", message);
        assertEquals(new Identifier("ping"), message.getBody().getBodyElement(0, null));
    }

    @Test(timeout = 60000)
    public void aPortInUseIsSkipped() throws Exception {
        final int first = portOf(new Receiver(transportWithoutLocalUri()).endpoint);
        // Takes the port after the first transport's, which the next transport
        // would otherwise bind.
        try {
            held.add(new ServerSocket(first + 1));
        } catch (IOException alreadyInUse) {
            // In use already: the next transport must skip it all the same.
        }
        final ChainTransport sender = transportWithoutLocalUri();
        final ChainTransport next = transportWithoutLocalUri();
        final Receiver receiver = new Receiver(next);
        final int port = portOf(receiver.endpoint);
        assertNotEquals(first, port);
        assertNotEquals(first + 1, port);

        ping(sender, receiver.endpoint);
        assertNotNull("the message arrives at the port bound",
                receiver.received.poll(10, TimeUnit.SECONDS));
    }
}

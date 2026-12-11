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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import esa.mo.mal.impl.transport.chain.ChainSettings;
import esa.mo.mal.impl.transport.chain.SniffTap;
import esa.mo.mal.impl.transport.chain.TapStage;
import esa.mo.testbed.transport.emulation.LinkFaults;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.ConcurrencyClass;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import org.ccsds.moims.mo.mal.transport.chain.Outbound;
import org.ccsds.moims.mo.mal.transport.chain.Stage;
import org.ccsds.moims.mo.mal.transport.chain.Tap;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Sniffing: with the setting on, each message a transport sends and receives
 * is logged as a message and as a frame, in the order of its encoding; the
 * octets of a frame logged are bounded; and a tap that fails does not stop the
 * message.
 */
public class SniffTest {

    private final List<ChainTransport> transports = new ArrayList<>();
    private final List<String> lines = new CopyOnWriteArrayList<>();
    private final Logger logger = Logger.getLogger(SniffTap.LOGGER_NAME);
    private final Handler capture = new Handler() {
        private final SimpleFormatter formatter = new SimpleFormatter();

        @Override
        public void publish(final LogRecord record) {
            lines.add(formatter.formatMessage(record));
        }

        @Override
        public void flush() {
            // nothing buffered
        }

        @Override
        public void close() {
            // nothing to release
        }
    };

    @BeforeClass
    public static void setUpClass() throws Exception {
        TestArea.register();
        System.setProperty(MALElementStreamFactory.FACTORY_PROP_NAME_PREFIX + "."
                + FaultyLoopbackBinding.PROTOCOL,
                "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory");
    }

    @Before
    public void setUp() {
        logger.addHandler(capture);
    }

    @After
    public void tearDown() throws Exception {
        logger.removeHandler(capture);
        for (final ChainTransport transport : transports) {
            transport.close();
        }
    }

    private ChainTransport transport(final Map<String, String> properties) throws Exception {
        final ChainTransport transport = new ChainTransport(FaultyLoopbackBinding.PROTOCOL,
                new FaultyLoopbackBinding(new LinkFaults(), properties), properties);
        transport.init();
        transports.add(transport);
        return transport;
    }

    /**
     * Sends one ping from a consumer to a provider and waits for it.
     */
    private void ping(final Map<String, String> properties) throws Exception {
        final ChainTransport provider = transport(properties);
        final ChainTransport consumer = transport(properties);
        final BlockingQueue<MALMessage> received = new LinkedBlockingQueue<>();
        final MALEndpoint providerEndpoint = provider.createEndpoint("provider", null, null);
        providerEndpoint.setMessageListener(new Listener(received));
        providerEndpoint.startMessageDelivery();
        final MALEndpoint consumerEndpoint = consumer.createEndpoint("consumer", null, null);
        consumerEndpoint.sendMessage(consumerEndpoint.createMessage(new Blob(new byte[0]),
                providerEndpoint.getURI(), Time.now(), InteractionType.SEND,
                MALSendOperation.SEND_STAGE, 1L, new UShort(TestArea.AREA),
                new UShort(TestArea.SERVICE), new UShort(TestArea.PING),
                new UOctet((short) TestArea.AREA_VERSION), false, new NamedValueList(), null,
                new Identifier("ping-0")));
        assertNotNull("the ping arrives", received.poll(10, TimeUnit.SECONDS));
    }

    private int indexOf(final String prefix) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startsWith(prefix)) {
                return i;
            }
        }
        return -1;
    }

    private String line(final String prefix) {
        final int index = indexOf(prefix);
        assertTrue("a line starting with " + prefix + " in " + lines, index >= 0);
        return lines.get(index);
    }

    @Test(timeout = 30000)
    public void withoutTheSettingNothingIsLogged() throws Exception {
        ping(new HashMap<>());
        assertEquals("[]", lines.toString());
    }

    @Test(timeout = 30000)
    public void eachMessageIsLoggedAsAMessageAndAsAFrameInTheOrderOfItsEncoding()
            throws Exception {
        final Map<String, String> properties = new HashMap<>();
        properties.put(ChainSettings.GLOBAL_PREFIX + ChainSettings.SNIFF, "true");
        ping(properties);

        final String sent = line("OUTBOUND message to ");
        assertTrue(sent, sent.contains("interactionType=SEND"));
        assertTrue(sent, sent.contains("body [ping-0]"));
        final String sentFrame = line("OUTBOUND frame to ");
        final String receivedFrame = line("INBOUND frame from ");
        final String received = line("INBOUND message from ");
        assertTrue(received, received.contains("body [ping-0]"));
        assertTrue("the message before its frame",
                indexOf("OUTBOUND message") < indexOf("OUTBOUND frame"));
        assertTrue("the frame before its message",
                indexOf("INBOUND frame") < indexOf("INBOUND message"));
        assertEquals("the frame received is the frame sent",
                sentFrame.substring(sentFrame.indexOf(": ")),
                receivedFrame.substring(receivedFrame.indexOf(": ")));
        final Matcher octets = Pattern.compile(": (\\d+) octets: ").matcher(sentFrame);
        assertTrue(sentFrame, octets.find());
        final int length = Integer.parseInt(octets.group(1));
        final int shown = (sentFrame.length() - octets.end() + 1) / 3;
        assertEquals("every octet of a short frame", length, shown);
    }

    @Test(timeout = 30000)
    public void theOctetsOfAFrameLoggedAreBounded() throws Exception {
        final Map<String, String> properties = new HashMap<>();
        properties.put(FaultyLoopbackBinding.PREFIX + ChainSettings.SNIFF, "true");
        properties.put(FaultyLoopbackBinding.PREFIX + ChainSettings.SNIFF_BYTES, "4");
        ping(properties);
        final String frame = line("OUTBOUND frame to ");
        assertTrue(frame, Pattern.compile(": \\d+ octets: [0-9a-f]{2}( [0-9a-f]{2}){3} \\.\\.\\.$")
                .matcher(frame).find());
    }

    @Test
    public void aFailingTapDoesNotStopTheMessage() throws Exception {
        final Tap failing = new Tap() {
            @Override
            public void message(final Direction direction, final Exchange exchange) {
                throw new IllegalStateException("tap failure");
            }

            @Override
            public void frame(final Direction direction, final Exchange exchange) {
                throw new IllegalStateException("tap failure");
            }
        };
        final Stage passThrough = new Stage() {
            @Override
            public ConcurrencyClass concurrency() {
                return ConcurrencyClass.STATELESS;
            }

            @Override
            public CapabilitySet requires() {
                return CapabilitySet.EMPTY;
            }

            @Override
            public CapabilitySet provides() {
                return CapabilitySet.EMPTY;
            }

            @Override
            public void outbound(final Exchange exchange, final Outbound next)
                    throws MALException {
                next.forward(exchange);
            }

            @Override
            public void inbound(final Exchange exchange, final Inbound next)
                    throws MALException {
                next.deliver(exchange);
            }
        };
        final Exchange exchange = (Exchange) Proxy.newProxyInstance(
                Exchange.class.getClassLoader(), new Class<?>[]{Exchange.class},
                (proxy, method, args) -> method.getName().equals("bytes")
                ? ByteBuffer.wrap(new byte[]{1}) : null);
        final TapStage stage = new TapStage(passThrough, failing);
        final List<String> passed = new ArrayList<>();
        stage.outbound(exchange, forwarded -> passed.add("outbound"));
        stage.inbound(exchange, delivered -> passed.add("inbound"));
        assertEquals("[outbound, inbound]", passed.toString());
    }

    /**
     * A listener that queues the messages received.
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
            for (final MALMessage message : messages) {
                received.add(message);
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

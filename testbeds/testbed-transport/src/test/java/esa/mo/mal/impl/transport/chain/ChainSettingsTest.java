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
package esa.mo.mal.impl.transport.chain;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.Test;

/**
 * Every chain setting is optional: unset properties take their defaults, set
 * ones are read under the transport's prefix, and invalid ones are rejected
 * with the property named.
 */
public class ChainSettingsTest {

    private static final String PREFIX = "org.ccsds.moims.mo.mal.transport.test.";

    private static ChainSettings parse(final String... pairs) throws MALException {
        final Map<String, String> properties = new HashMap<String, String>();
        for (int i = 0; i < pairs.length; i += 2) {
            properties.put(PREFIX + pairs[i], pairs[i + 1]);
        }
        return ChainSettings.parse(properties, PREFIX);
    }

    @Test
    public void nothingSetGivesTheDefaults() throws Exception {
        for (final ChainSettings settings : new ChainSettings[]{
            ChainSettings.parse(null, PREFIX), parse(), parse("egressbytes", " ")}) {
            assertEquals(PriorityEgress.DEFAULT_FRAMES_PER_CLASS, settings.framesPerClass());
            assertEquals(PriorityEgress.DEFAULT_BYTES_PER_CLASS, settings.bytesPerClass());
            assertEquals(ChainSettings.DEFAULT_ADMISSION_TIMEOUT_MILLIS, settings.admissionTimeoutMillis());
        }
        assertEquals(32, PriorityEgress.DEFAULT_FRAMES_PER_CLASS);
        assertEquals(4L * 1024 * 1024, PriorityEgress.DEFAULT_BYTES_PER_CLASS);
    }

    @Test
    public void setValuesAreRead() throws Exception {
        final ChainSettings settings = parse("egresscapacity", "8",
                "egressbytes", "65536", "admissiontimeout", "2500");
        assertEquals(8, settings.framesPerClass());
        assertEquals(65536, settings.bytesPerClass());
        assertEquals(2500, settings.admissionTimeoutMillis());
        assertEquals("zero disables", -1, parse("admissiontimeout", "0").admissionTimeoutMillis());
        assertEquals("other prefixes are ignored", PriorityEgress.DEFAULT_FRAMES_PER_CLASS,
                ChainSettings.parse(java.util.Collections.singletonMap("egresscapacity", "8"),
                        PREFIX).framesPerClass());
    }

    /**
     * The former chain-mode switch is accepted with any value and changes
     * nothing, so existing configurations keep working.
     */
    @Test
    public void sniffingIsOffByDefaultAndSetGloballyOrPerTransport() throws Exception {
        final ChainSettings defaults = parse();
        assertFalse(defaults.sniff());
        assertEquals(ChainSettings.DEFAULT_SNIFF_BYTES, defaults.sniffBytes());

        final Map<String, String> global = new HashMap<>();
        global.put(ChainSettings.GLOBAL_PREFIX + ChainSettings.SNIFF, "true");
        global.put(ChainSettings.GLOBAL_PREFIX + ChainSettings.SNIFF_BYTES, "16");
        final ChainSettings everywhere = ChainSettings.parse(global, PREFIX);
        assertTrue(everywhere.sniff());
        assertEquals(16, everywhere.sniffBytes());
        assertTrue(everywhere.describe().contains("sniffing on"));

        global.put(PREFIX + ChainSettings.SNIFF, "false");
        global.put(PREFIX + ChainSettings.SNIFF_BYTES, "0");
        final ChainSettings overridden = ChainSettings.parse(global, PREFIX);
        assertFalse("the transport's own setting wins", overridden.sniff());
        assertEquals(0, overridden.sniffBytes());
    }

    @Test
    public void theMaximumMessageSizeIsUnsetByDefaultAndSetGloballyOrPerTransport()
            throws Exception {
        assertEquals(Integer.MAX_VALUE, parse().maxMessageBytes());
        assertFalse(parse().describe().contains("received messages"));

        final Map<String, String> properties = new HashMap<>();
        properties.put(ChainSettings.GLOBAL_PREFIX + "maxmessagebytes", "5000000");
        final ChainSettings everywhere = ChainSettings.parse(properties, PREFIX);
        assertEquals(5000000, everywhere.maxMessageBytes());
        assertTrue(everywhere.describe().contains("received messages of at most 5000000 bytes"));

        properties.put(PREFIX + "maxmessagebytes", "200");
        assertEquals("the transport's own setting wins", 200,
                ChainSettings.parse(properties, PREFIX).maxMessageBytes());
        assertEquals("more than any message can have", Integer.MAX_VALUE,
                parse("maxmessagebytes", "3000000000").maxMessageBytes());
    }

    @Test
    public void theEncodingStageIsObservedOnlyWithSniffingOn() throws Exception {
        final IntCodecStage codec = new IntCodecStage();
        assertTrue(parse().encoding(codec) == codec);
        assertTrue(parse(ChainSettings.SNIFF, "true").encoding(codec) instanceof TapStage);
    }

    @Test
    public void theFormerChainSwitchIsIgnored() throws Exception {
        for (final String value : new String[]{"true", "false", "maybe"}) {
            assertEquals(ChainSettings.DEFAULT_ADMISSION_TIMEOUT_MILLIS,
                    parse("chain", value).admissionTimeoutMillis());
        }
    }

    @Test
    public void invalidValuesNameTheProperty() {
        final String[][] invalid = {{"egresscapacity", "0"}, {"egresscapacity", "many"},
            {"egresscapacity", "3000000000"}, {"egressbytes", "-1"}, {"egressbytes", "4MiB"},
            {"sniffbytes", "-1"}, {"maxmessagebytes", "0"}, {"maxmessagebytes", "10MB"},
            {"admissiontimeout", "soon"}};
        for (final String[] pair : invalid) {
            try {
                parse(pair[0], pair[1]);
                fail(pair[0] + "=" + pair[1] + " must be rejected");
            } catch (MALException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains(PREFIX + pair[0]));
            }
        }
    }
    @Test
    public void orderingIsOffUnlessSet() throws Exception {
        assertFalse(ChainSettings.parse(null, PREFIX).ordering());
        assertFalse(parse("ordering", " ").ordering());
        assertFalse(parse("ordering", "false").ordering());
        assertTrue(parse("ordering", "TRUE").ordering());
        try {
            parse("ordering", "yes");
            fail("an invalid value is rejected");
        } catch (MALException expected) {
            assertTrue(expected.getMessage().contains(PREFIX + "ordering"));
        }
    }

    @Test
    public void theReorderTimeoutDefaultsAndCanBeDisabled() throws Exception {
        assertEquals(ChainSettings.DEFAULT_REORDER_TIMEOUT_MILLIS,
                ChainSettings.parse(null, PREFIX).reorderTimeoutMillis());
        assertEquals(1000, ChainSettings.DEFAULT_REORDER_TIMEOUT_MILLIS);
        assertEquals(250, parse("reordertimeout", "250").reorderTimeoutMillis());
        assertEquals(-1, parse("reordertimeout", "0").reorderTimeoutMillis());
        try {
            parse("reordertimeout", "soon");
            fail("an invalid value is rejected");
        } catch (MALException expected) {
            assertTrue(expected.getMessage().contains(PREFIX + "reordertimeout"));
        }
    }

    @Test
    public void theReorderLimitsDefaultAndMustBePositive() throws Exception {
        final ChainSettings defaults = ChainSettings.parse(null, PREFIX);
        assertEquals(OrderingStage.DEFAULT_MAX_FLOWS, defaults.reorderFlows());
        assertEquals(OrderingStage.DEFAULT_MAX_HELD, defaults.reorderHeld());
        assertEquals(4096, OrderingStage.DEFAULT_MAX_FLOWS);
        assertEquals(1024, OrderingStage.DEFAULT_MAX_HELD);
        final ChainSettings set = parse("reorderflows", "16", "reorderheld", "64");
        assertEquals(16, set.reorderFlows());
        assertEquals(64, set.reorderHeld());
        final String[][] invalid = {{"reorderflows", "0"}, {"reorderflows", "many"},
            {"reorderheld", "-1"}, {"reorderheld", "3000000000"}};
        for (final String[] pair : invalid) {
            try {
                parse(pair[0], pair[1]);
                fail(pair[0] + "=" + pair[1] + " must be rejected");
            } catch (MALException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains(PREFIX + pair[0]));
            }
        }
    }

    /**
     * With ordering on, the chain stamps each outgoing message of a flow with
     * the next order sequence; with it off, nothing is added.
     */
    @Test(timeout = 30000)
    public void orderingStampsOutgoingMessages() throws Exception {
        for (final boolean on : new boolean[]{false, true}) {
            final List<NamedValueList> sent = new CopyOnWriteArrayList<NamedValueList>();
            final Link link = new Link() {
                @Override
                public void send(final ByteBuffer frame) {
                }

                @Override
                public void send(final ByteBuffer frame, final Exchange exchange) {
                    sent.add(exchange.header().getSupplements());
                }

                @Override
                public URI remote() {
                    return new URI("test://peer");
                }

                @Override
                public void close() {
                }
            };
            final ChainSettings settings = parse("ordering", Boolean.toString(on));
            final Chain chain = settings.applyTo(ChainBuilder.overLink(link,
                    CapabilitySet.of(Capability.RELIABLE))).deliveringTo(x -> {
                    }).build();
            try {
                for (int i = 0; i < 3; i++) {
                    final MALMessageHeader header = new MALMessageHeader(new Identifier("a"), null,
                            new Identifier("b"), null, null, null, 1L, new UShort(1), new UShort(2),
                            new UShort(3), null, false, new NamedValueList());
                    final Exchange exchange = chain.outbound(header, null);
                    exchange.setBytes(ByteBuffer.wrap(new byte[]{1}));
                    chain.send(exchange, 1000).get(10, TimeUnit.SECONDS);
                }
            } finally {
                chain.close();
            }
            for (int i = 0; i < 3; i++) {
                final UShort seq = OrderSeq.read(sent.get(i));
                if (on) {
                    assertEquals(i, seq.getValue());
                } else {
                    assertNull(seq);
                }
            }
        }
    }

    @Test
    public void reliabilityIsOffByDefaultAndItsSettingsHaveDefaults() throws Exception {
        final ChainSettings settings = parse();
        assertFalse(settings.reliability());
        assertEquals(ChainSettings.DEFAULT_RTO_MILLIS, settings.rtoMillis());
        assertEquals(ChainSettings.DEFAULT_MAX_ATTEMPTS, settings.maxAttempts());
        assertEquals(ChainSettings.DEFAULT_BACKOFF, settings.backoff(), 0);
        assertEquals(ChainSettings.DEFAULT_WINDOW, settings.window());
        assertEquals(0, settings.ackDelayMillis());
        assertEquals(ChainSettings.DEFAULT_REORDER_TIMEOUT_MILLIS, settings.reorderTimeoutMillis());
        // 2000 + 4000 + 8000 + 16000 + 32000 ms.
        assertEquals(62000, settings.retransmissionSpanMillis());
    }

    @Test
    public void withReliabilityTheReorderTimeoutDefaultsToTheRetransmissionSpan() throws Exception {
        final ChainSettings settings = parse("reliability", "true", "rto", "100",
                "maxattempts", "3", "backoff", "1.5", "window", "64", "ackdelay", "20");
        assertTrue(settings.reliability());
        assertEquals(100, settings.rtoMillis());
        assertEquals(3, settings.maxAttempts());
        assertEquals(1.5, settings.backoff(), 0);
        assertEquals(64, settings.window());
        assertEquals(20, settings.ackDelayMillis());
        // 100 + 150 + 225 ms.
        assertEquals(475, settings.retransmissionSpanMillis());
        assertEquals(475, settings.reorderTimeoutMillis());
        assertEquals("a set reorder timeout is kept", 5000,
                parse("reliability", "true", "reordertimeout", "5000").reorderTimeoutMillis());
    }

    @Test
    public void invalidReliabilitySettingsAreRejected() throws Exception {
        for (final String[] invalid : new String[][]{
            {"reliability", "yes"}, {"rto", "0"}, {"maxattempts", "-1"}, {"backoff", "0.5"},
            {"backoff", "x"}, {"window", "65"}, {"window", "0"}, {"ackdelay", "-1"}}) {
            try {
                parse(invalid);
                fail("accepted " + invalid[0] + "=" + invalid[1]);
            } catch (MALException ex) {
                assertTrue(ex.getMessage(), ex.getMessage().contains(PREFIX + invalid[0]));
            }
        }
        try {
            parse("reliability", "true", "reordertimeout", "0");
            fail("accepted reliability with an indefinite reorder wait");
        } catch (MALException ex) {
            assertTrue(ex.getMessage(), ex.getMessage().contains(PREFIX + "reordertimeout"));
        }
    }

    @Test
    public void withReliabilityTheChainsCarryNoOrderingStage() throws Exception {
        final List<NamedValueList> sent = new CopyOnWriteArrayList<NamedValueList>();
        final Link link = new Link() {
            @Override
            public void send(final ByteBuffer frame) {
            }

            @Override
            public void send(final ByteBuffer frame, final Exchange exchange) {
                sent.add(exchange.supplements());
            }

            @Override
            public URI remote() {
                return new URI("test://peer");
            }

            @Override
            public void close() {
            }
        };
        final ChainSettings settings = parse("ordering", "true", "reliability", "true");
        final Chain chain = settings.applyTo(ChainBuilder.overLink(link,
                CapabilitySet.of(Capability.RELIABLE))).deliveringTo(x -> {
                }).build();
        try {
            final MALMessageHeader header = new MALMessageHeader(new Identifier("a"), null,
                    new Identifier("b"), null, null, null, 1L, new UShort(1), new UShort(2),
                    new UShort(3), null, false, new NamedValueList());
            final Exchange exchange = chain.outbound(header, null);
            exchange.setBytes(ByteBuffer.wrap(new byte[]{1}));
            chain.send(exchange, 1000).get(10, TimeUnit.SECONDS);
        } finally {
            chain.close();
        }
        assertNull("the transport, not the chain, stamps the sequence", OrderSeq.read(sent.get(0)));
    }
}

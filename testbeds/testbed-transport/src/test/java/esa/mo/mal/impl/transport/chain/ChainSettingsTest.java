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
}

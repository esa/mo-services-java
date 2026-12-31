/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO SPP Transport Framework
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
package esa.mo.mal.transport.spp;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import esa.mo.mal.encoder.binary.fixed.FixedBinaryDecoder;
import esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory;
import esa.mo.testbed.transport.AllocatedMemory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.Attribute;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Duration;
import org.ccsds.moims.mo.mal.structures.FineTime;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.IdentifierList;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValue;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.ObjectRef;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.ULong;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.structures.Union;
import org.ccsds.moims.mo.mal.transport.chain.Priority;
import org.junit.Test;

/**
 * The secondary header of CCSDS 524.1-W-2 (draft 0.1, table 3-3 and section
 * 4, without Varint and without an Identifier dictionary): its octets, built
 * by hand from the draft; the supplements of every Attribute type; segmented
 * headers; and the decoding of headers that leave out From and To, use an
 * unknown Version Number or a dictionary index.
 */
public class SPPDraftHeaderTest {

    private static final int QUALIFIER = 247;
    private static final int SEGMENT_SIZE = 256;
    private static final String FROM = "malspp:247/100/1";
    private static final String TO = "malspp:247/200/2";
    /**
     * MAL::Time 0 (1970-01-01) in the CDS format of the binary encoding: day
     * 4383 since 1958-01-01, then milliseconds of the day.
     */
    private static final byte[] TIME_ZERO = {0x11, 0x1F, 0, 0, 0, 0};

    private final SPPURIRepresentation uriRep = new SPPURIRepresentationSimple();
    private final SPPConfiguration configuration = new SPPConfiguration(true, SEGMENT_SIZE,
            true, true, false, true, false, false, false, true);
    private final MALElementStreamFactory factory;

    public SPPDraftHeaderTest() throws MALException {
        factory = MALElementStreamFactory.newFactoryForClass(
                FixedBinaryStreamFactory.class.getName(), new HashMap<>());
    }

    /**
     * Builds octets, most significant first.
     */
    private static final class Octets {

        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        Octets u8(final int value) {
            out.write(value);
            return this;
        }

        Octets u16(final int value) {
            return u8(value >>> 8).u8(value & 0xFF);
        }

        Octets u32(final long value) {
            return u16((int) (value >>> 16) & 0xFFFF).u16((int) value & 0xFFFF);
        }

        Octets u64(final long value) {
            return u32(value >>> 32).u32(value & 0xFFFFFFFFL);
        }

        Octets raw(final byte[] value) {
            out.write(value, 0, value.length);
            return this;
        }

        Octets identifier(final String value) {
            final byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
            return u32(utf8.length).raw(utf8);
        }

        byte[] get() {
            return out.toByteArray();
        }
    }

    private SPPMessageHeader header(final InteractionType type, final UOctet stage,
            final boolean isError, final Blob authenticationId, final NamedValueList supplements) {
        final SPPMessageHeader header = new SPPMessageHeader(factory, configuration, null,
                QUALIFIER, uriRep, null, new Identifier(FROM), authenticationId,
                new Identifier(TO), new Time(0), type, stage, 42L, new UShort(4), new UShort(5),
                new UShort(6), new UOctet((short) 1), isError, supplements);
        header.setVersion(SPPMessageHeader.VERSION_524_1_W_2);
        return header;
    }

    private byte[] encode(final SPPMessageHeader header) throws MALException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        factory.createOutputStream(out).writeHeader(header);
        return out.toByteArray();
    }

    private SPPMessageHeader decode(final byte[] packet) throws MALException {
        final SPPMessageHeader header = new SPPMessageHeader(factory, configuration, null,
                QUALIFIER, uriRep, null);
        factory.createInputStream(new ByteArrayInputStream(packet)).readHeader(header);
        return header;
    }

    private static NamedValueList supplements(final Object... namesAndValues) {
        final NamedValueList list = new NamedValueList();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            list.add(new NamedValue(new Identifier((String) namesAndValues[i]),
                    (Attribute) namesAndValues[i + 1]));
        }
        return list;
    }

    @Test
    public void aDeclaredLengthIsNotReservedBeforeItsOctetsAreRead() {
        final byte[] encoded = new Octets().u32(500000000).u8(1).u8(2).u8(3).get();
        final SPPDraftEncoding.Reader reader = new SPPDraftEncoding.Reader(
                new FixedBinaryDecoder(encoded, null, false));
        final long before = AllocatedMemory.ofThisThread();
        try {
            reader.string();
            fail("a String without its octets must be refused");
        } catch (MALException expected) {
            final long reserved = AllocatedMemory.ofThisThread() - before;
            assertTrue("reserved " + reserved + " bytes", reserved < 1000000);
        }
    }

    @Test
    public void aTelecommandHeaderHasTheLayoutOfTheDraft() throws Exception {
        final byte[] encoded = encode(header(InteractionType.SEND, null, false,
                new Blob(new byte[0]), supplements("orderSeq", new UShort(7))));
        final byte[] expected = new Octets()
                // Primary header: version 000, type 1 (TC), secondary header
                // flag 1, APID 200 (the destination); unsegmented, count 0;
                // length 0 (set when the packet is sent).
                .u16(0x1000 | 0x0800 | 200).u16(0xC000).u16(0)
                // Version Number 001, SDU Type 0 (SEND)
                .u8(0x20)
                .u16(4).u16(5).u16(6).u8(1).u64(42)
                // Is Error 0, From 1, To 1, Supplements 1, Authentication Id 0
                .u8(0x70)
                .raw(TIME_ZERO)
                .identifier(FROM).identifier(TO)
                // One entry: name, presence flag, tag (UShort short form 10 - 1)
                .u32(1).identifier("orderSeq").u8(1).u8(9).u16(7)
                .get();
        assertArrayEquals(expected, encoded);
    }

    @Test
    public void aTelemetryHeaderCarriesTheSourceApidTheErrorAndTheAuthenticationId()
            throws Exception {
        final byte[] encoded = encode(header(InteractionType.REQUEST,
                MALRequestOperation.REQUEST_RESPONSE_STAGE, true,
                new Blob(new byte[]{1, 2, 3}), new NamedValueList()));
        final byte[] expected = new Octets()
                // Type 0 (TM), APID 100 (the source)
                .u16(0x0800 | 100).u16(0xC000).u16(0)
                // SDU Type 4 (REQUEST response or error)
                .u8(0x20 | 4)
                .u16(4).u16(5).u16(6).u8(1).u64(42)
                // Is Error 1, From 1, To 1, Supplements 0, Authentication Id 1
                .u8(0x80 | 0x40 | 0x20 | 0x08)
                .raw(TIME_ZERO)
                .identifier(FROM).identifier(TO)
                .u64(3).u8(1).u8(2).u8(3)
                .get();
        assertArrayEquals(expected, encoded);

        final SPPMessageHeader decoded = decode(encoded);
        assertEquals(SPPMessageHeader.VERSION_524_1_W_2, decoded.getVersion());
        assertEquals(InteractionType.REQUEST, decoded.getInteractionType());
        assertEquals(MALRequestOperation.REQUEST_RESPONSE_STAGE, decoded.getInteractionStage());
        assertTrue(decoded.getIsErrorMessage());
        assertEquals(new Identifier(FROM), decoded.getFrom());
        assertEquals(new Identifier(TO), decoded.getTo());
        assertArrayEquals(new byte[]{1, 2, 3}, decoded.getAuthenticationId().getValue());
        assertEquals(Long.valueOf(42), decoded.getTransactionId());
        assertEquals(new UShort(4), decoded.getServiceArea());
        assertEquals(new UShort(5), decoded.getService());
        assertEquals(new UShort(6), decoded.getOperation());
        assertEquals(new UOctet((short) 1), decoded.getAreaVersion());
        assertEquals(new Time(0), decoded.getTimestamp());
        assertEquals(0, decoded.getSupplements().size());
        assertEquals(encoded.length,
                SPPMessageHeader.encodedLength(factory, configuration, QUALIFIER, uriRep, encoded));
    }

    @Test
    public void supplementsOfEveryAttributeTypeSurviveTheHeader() throws Exception {
        final IdentifierList domain = new IdentifierList();
        domain.add(new Identifier("esa"));
        domain.add(new Identifier("sat"));
        final ObjectRef<?> ref = new ObjectRef<>(domain, null, new Identifier("key"),
                new UInteger(3));
        final NamedValueList sent = supplements(
                "blob", new Blob(new byte[]{9, 8, 7}),
                "boolean", new Union(Boolean.TRUE),
                "duration", new Duration(1.5),
                "float", new Union(1.25f),
                "double", new Union(-2.5),
                "identifier", new Identifier("id"),
                "octet", new Union((byte) -3),
                "uoctet", new UOctet((short) 255),
                "short", new Union((short) -300),
                "ushort", new UShort(65535),
                "integer", new Union(-70000),
                "uinteger", new UInteger(4294967295L),
                "long", new Union(-5000000000L),
                "ulong", new ULong(BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE)),
                "string", new Union("text é"),
                "time", new Time(1700000000123L),
                "finetime", new FineTime(1700000000123000000L),
                "uri", new URI("malspp:247/1/2"),
                "objectref", ref,
                "null", null);
        final SPPMessageHeader decoded = decode(encode(header(InteractionType.SEND, null, false,
                new Blob(new byte[0]), sent)));
        final NamedValueList received = decoded.getSupplements();
        assertEquals(sent.size(), received.size());
        for (int i = 0; i < sent.size(); i++) {
            final NamedValue expected = sent.get(i);
            final NamedValue actual = received.get(i);
            assertEquals(expected.getName(), actual.getName());
            if (expected.getValue() instanceof ObjectRef) {
                // The draft encodes no type for an ObjectRef.
                final ObjectRef<?> decodedRef = (ObjectRef<?>) actual.getValue();
                assertEquals(ref.getDomain(), decodedRef.getDomain());
                assertEquals(ref.getKey(), decodedRef.getKey());
                assertEquals(ref.getObjectVersion(), decodedRef.getObjectVersion());
                assertNull(decodedRef.getabsoluteSFP());
            } else {
                assertEquals(expected.getName().getValue(), expected.getValue(), actual.getValue());
            }
        }
    }

    @Test
    public void theSupplementsOfReliabilityTakeTheirDocumentedLength() throws Exception {
        final int bare = encode(header(InteractionType.SEND, null, false,
                new Blob(new byte[0]), new NamedValueList())).length;
        final NamedValueList data = supplements("orderSeq", new UShort(7),
                "flowId", new ULong(BigInteger.valueOf(Long.MAX_VALUE)));
        assertEquals(40, encode(header(InteractionType.SEND, null, false,
                new Blob(new byte[0]), data)).length - bare);
        final NamedValueList acknowledgement = supplements("flowId",
                new ULong(BigInteger.valueOf(Long.MAX_VALUE)), "ackSeq", new UShort(7),
                "ackMask", new ULong(BigInteger.ZERO));
        Priority.write(acknowledgement, Priority.CONTROL);
        assertEquals(74, encode(header(InteractionType.SEND, null, false,
                new Blob(new byte[0]), acknowledgement)).length - bare);
    }

    @Test
    public void aSegmentedHeaderHasItsCounterAfterTheTimestamp() throws Exception {
        final SPPMessageHeader header = header(InteractionType.SEND, null, false,
                new Blob(new byte[0]), supplements("orderSeq", new UShort(7)));
        header.setSegmentFlags((byte) 0x40);
        final byte[] encoded = encode(header);
        // Primary header 6, fixed secondary header 17, timestamp 6
        assertEquals(29, header.segmentCounterOffset(encoded));
        assertEquals(0x40, encoded[2] & 0xC0);
        assertEquals(0, ByteBuffer.wrap(encoded).getInt(29));
        assertEquals(42, SPPMessageHeader.transactionIdOf(encoded));
    }

    @Test
    public void segmentedMessagesReassembleWithTheirSupplements() throws Exception {
        final SPPMessageHeader header = header(InteractionType.SEND, null, false,
                new Blob(new byte[0]), supplements("orderSeq", new UShort(7),
                        "flowId", new ULong(BigInteger.valueOf(123456789L))));
        header.setSegmentFlags((byte) 0x40);
        final byte[] hdrBuf = encode(header);
        final byte[] body = new byte[3000];
        new Random(1).nextBytes(body);

        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        SPPMessage.writeSegments(hdrBuf, header.segmentCounterOffset(hdrBuf), body,
                SEGMENT_SIZE - (hdrBuf.length - 6), null, out);
        final List<byte[]> packets = new ArrayList<>();
        for (final ByteBuffer packet : SPPBinding.packets(ByteBuffer.wrap(out.toByteArray()))) {
            final byte[] bytes = new byte[packet.remaining()];
            packet.get(bytes);
            packets.add(bytes);
        }
        assertTrue("several segments", packets.size() > 2);
        for (int i = 0; i < packets.size(); i++) {
            assertEquals("segment counter of segment " + i, i,
                    decode(packets.get(i)).getSegmentCounter());
        }

        final SPPSegmentsHandler handler = new SPPSegmentsHandler(
                packet -> SPPMessageHeader.encodedLength(factory, configuration, QUALIFIER,
                        uriRep, packet),
                packet -> decode(packet).getSegmentCounter(), 0, Integer.MAX_VALUE);
        byte[] message = null;
        for (int i = packets.size() - 1; i >= 0; i--) {
            final byte[] packet = packets.get(i);
            handler.addSegment((packet[2] & 0xC0) >> 6, packet, 0);
            final byte[] next = handler.getNextMessage();
            if (next != null) {
                message = next;
            }
        }
        assertTrue("reassembled", message != null);
        final int headerLength = SPPMessageHeader.encodedLength(factory, configuration,
                QUALIFIER, uriRep, message);
        assertEquals(hdrBuf.length, headerLength);
        assertArrayEquals(body, Arrays.copyOfRange(message, headerLength, message.length));
        assertEquals(header.getSupplements(), decode(message).getSupplements());
    }

    @Test
    public void fromAndToLeftOutAreDeducedForTheEndTheApidIdentifies() throws Exception {
        final byte[] telecommand = new Octets()
                .u16(0x1000 | 0x0800 | 200).u16(0xC000).u16(0)
                .u8(0x20).u16(4).u16(5).u16(6).u8(1).u64(42)
                .u8(0x00)
                .raw(TIME_ZERO)
                .get();
        final SPPMessageHeader tc = decode(telecommand);
        assertEquals(new Identifier("malspp:" + QUALIFIER + "/200"), tc.getTo());
        assertNull(tc.getFrom());

        final byte[] telemetry = new Octets()
                .u16(0x0800 | 100).u16(0xC000).u16(0)
                .u8(0x20 | 4).u16(4).u16(5).u16(6).u8(1).u64(42)
                .u8(0x00)
                .raw(TIME_ZERO)
                .get();
        final SPPMessageHeader tm = decode(telemetry);
        assertEquals(new Identifier("malspp:" + QUALIFIER + "/100"), tm.getFrom());
        assertNull(tm.getTo());
    }

    @Test
    public void anUnknownVersionNumberIsRejected() throws Exception {
        final byte[] packet = encode(header(InteractionType.SEND, null, false,
                new Blob(new byte[0]), new NamedValueList()));
        packet[6] = (byte) ((packet[6] & 0x1F) | (2 << 5));
        try {
            decode(packet);
            fail("Version Number 2 is accepted");
        } catch (MALException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("Version Number"));
        }
    }

    @Test
    public void anIdentifierDictionaryIndexIsRejected() throws Exception {
        final byte[] packet = new Octets()
                .u16(0x1000 | 0x0800 | 200).u16(0xC000).u16(0)
                .u8(0x20).u16(4).u16(5).u16(6).u8(1).u64(42)
                .u8(0x40)
                .raw(TIME_ZERO)
                .u32(0xFFFFFFFFL)
                .get();
        try {
            decode(packet);
            fail("a dictionary index is accepted");
        } catch (MALException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("dictionary"));
        }
    }

    @Test
    public void theSecondaryHeaderVersionIsASettingWithADefault() throws Exception {
        assertEquals(SPPMessageHeader.VERSION_524_1_B_1, SPPBinding.secondaryHeaderVersion(null));
        final Map<String, String> properties = new HashMap<>();
        assertEquals(SPPMessageHeader.VERSION_524_1_B_1,
                SPPBinding.secondaryHeaderVersion(properties));
        properties.put(SPPBinding.SECONDARY_HEADER_VERSION_PROPERTY, "1");
        assertEquals(SPPMessageHeader.VERSION_524_1_W_2,
                SPPBinding.secondaryHeaderVersion(properties));
        properties.put(SPPBinding.SECONDARY_HEADER_VERSION_PROPERTY, "2");
        try {
            SPPBinding.secondaryHeaderVersion(properties);
            fail("an invalid value is accepted");
        } catch (MALException expected) {
            assertTrue(expected.getMessage().contains(SPPBinding.SECONDARY_HEADER_VERSION_PROPERTY));
        }
    }
}

/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Binary encoder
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
package esa.mo.mal.encoder.binary.base;

import esa.mo.mal.encoder.binary.fixed.FixedBinaryDecoder;
import esa.mo.mal.encoder.binary.variable.VariableBinaryDecoder;
import esa.mo.mal.encoder.binary.split.SplitBinaryDecoder;
import esa.mo.mal.encoder.binary.split.SplitBinaryEncoder;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import org.ccsds.moims.mo.mal.MALDecoder;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.HeterogeneousList;
import org.ccsds.moims.mo.mal.structures.UOctetList;
import static org.junit.Assert.*;
import org.junit.Test;

public class BaseBinaryDecoderTest {

    private static ByteArrayInputStream fragmented(byte[] data, final int chunkSize) {
        return new ByteArrayInputStream(data) {
            @Override
            public synchronized int read(byte[] buffer, int offset, int length) {
                return super.read(buffer, offset, Math.min(length, chunkSize));
            }
        };
    }

    /** A length that no test sends the data of. */
    private static final int DECLARED = 500000000;

    /** The largest number of entries that a list may have. */
    private static final int MAX_ENTRIES = 1000000;

    /**
     * Records the size of the largest buffer that it was asked to fill, which
     * is the memory that the decoder reserved. Like the stream of a connection,
     * it does not tell how much data is still to come.
     */
    private static final class RecordingStream extends ByteArrayInputStream {

        private int largestBuffer = 0;

        RecordingStream(final byte[]... parts) {
            super(join(parts));
        }

        @Override
        public synchronized int read(byte[] buffer, int offset, int length) {
            largestBuffer = Math.max(largestBuffer, buffer.length);
            return super.read(buffer, offset, length);
        }

        @Override
        public synchronized int available() {
            return 0;
        }
    }

    private static byte[] join(final byte[]... parts) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            output.write(part, 0, part.length);
        }
        return output.toByteArray();
    }

    /** The length in the encoding with fields of a variable size. */
    private static byte[] variable(final int length) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int rest = length;
        while ((rest & ~127) != 0) {
            output.write((rest & 127) | 128);
            rest >>>= 7;
        }
        output.write(rest);
        return output.toByteArray();
    }

    private static byte[] fixed32(final int length) {
        return ByteBuffer.allocate(4).putInt(length).array();
    }

    private static byte[] fixed64(final long length) {
        return ByteBuffer.allocate(8).putLong(length).array();
    }

    /** Decodes one field of a message. */
    private interface Field {

        Object decode(MALDecoder decoder) throws MALException;
    }

    /**
     * Decodes a field whose data does not arrive, and checks that no memory was
     * reserved for the length that it declares.
     */
    private static void assertNotReserved(final String name, final RecordingStream input,
            final MALDecoder decoder, final Field field) {
        try {
            field.decode(decoder);
            fail(name + ": decoded without its data");
        } catch (MALException expected) {
            assertTrue(name + ": reserved " + input.largestBuffer + " bytes",
                    input.largestBuffer <= BaseBinaryDecoder.BLOCK_SIZE);
        }
    }

    @Test
    public void aDeclaredLengthIsNotReservedBeforeItsDataArrives() {
        final byte[] data = {1, 2, 3};
        final byte[] noFlags = {0};

        RecordingStream input = new RecordingStream(fixed32(DECLARED), data);
        assertNotReserved("fixed String", input, new FixedBinaryDecoder(input, null, false),
                MALDecoder::decodeString);
        input = new RecordingStream(fixed64(DECLARED), data);
        assertNotReserved("fixed Blob", input, new FixedBinaryDecoder(input, null, false),
                MALDecoder::decodeBlob);

        input = new RecordingStream(variable(DECLARED), data);
        assertNotReserved("variable String", input, new VariableBinaryDecoder(input, null),
                MALDecoder::decodeString);
        input = new RecordingStream(variable(DECLARED), data);
        assertNotReserved("variable Blob", input, new VariableBinaryDecoder(input, null),
                MALDecoder::decodeBlob);

        input = new RecordingStream(noFlags, variable(DECLARED), data);
        assertNotReserved("split String", input, new SplitBinaryDecoder(input, null),
                MALDecoder::decodeString);
        input = new RecordingStream(noFlags, variable(DECLARED), data);
        assertNotReserved("split Blob", input, new SplitBinaryDecoder(input, null),
                MALDecoder::decodeBlob);
        // The flags of all the fields come first, with a length of their own
        input = new RecordingStream(variable(DECLARED), data);
        assertNotReserved("split flags", input, new SplitBinaryDecoder(input, null),
                MALDecoder::decodeBoolean);
    }

    /**
     * A length of 2 GB or more is a number below zero in Java. Such a text
     * must not be taken for a missing one.
     */
    @Test
    public void aTextThatIsTooLongIsRefused() {
        final byte[] noFlags = {0};

        for (int length : new int[]{Integer.MIN_VALUE, -1}) {
            assertTextRefused(new FixedBinaryDecoder(fixed32(length), null, false), length);
            assertTextRefused(new VariableBinaryDecoder(variable(length), null), length);
            assertTextRefused(new SplitBinaryDecoder(join(noFlags, variable(length)), null), length);
        }
    }

    private static void assertTextRefused(final MALDecoder decoder, final int length) {
        try {
            fail("Decoded the text '" + decoder.decodeString() + "'");
        } catch (MALException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("its length is " + length));
        }
    }

    @Test
    public void theMemoryGrowsWithTheDataThatArrives() {
        byte[] arrived = new byte[300000];
        RecordingStream input = new RecordingStream(fixed32(DECLARED), arrived);
        try {
            new FixedBinaryDecoder(input, null, false).decodeString();
            fail("Decoded without all of its data");
        } catch (MALException expected) {
            assertTrue("Reserved " + input.largestBuffer + " bytes for " + arrived.length,
                    input.largestBuffer <= 2 * arrived.length);
        }
    }

    @Test
    public void aLongFieldThatArrivesInPiecesIsComplete() throws MALException {
        final int block = BaseBinaryDecoder.BLOCK_SIZE;
        for (int size : new int[]{block - 5, block - 4, block, block + 1, 2 * block, 5 * block + 3}) {
            byte[] value = new byte[size];
            for (int i = 0; i < size; i++) {
                value[i] = (byte) (i * 31 + i / 251);
            }
            // Between two other fields, which show whether bytes got lost
            FixedBinaryDecoder decoder = new FixedBinaryDecoder(new RecordingStream(
                    new byte[]{7}, fixed64(size), value, new byte[]{9}), null, false);
            assertEquals(Byte.valueOf((byte) 7), decoder.decodeOctet());
            assertArrayEquals("Blob of " + size, value, decoder.decodeBlob().getValue());
            assertEquals(Byte.valueOf((byte) 9), decoder.decodeOctet());
        }
    }

    @Test
    public void theFlagsOfALongMessageAreComplete() throws MALException {
        final int block = BaseBinaryDecoder.BLOCK_SIZE;
        final String value = "x".repeat(3 * block);
        // With their length (3 bytes), the flags fill the first block, are one
        // byte longer than it, and are several blocks long
        for (int size : new int[]{block - 3, block - 2, 5 * block}) {
            final int flags = 8 * size;
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            SplitBinaryEncoder encoder = new SplitBinaryEncoder(output, null);
            encoder.encodeString(value);
            for (int i = 0; i < flags; i++) {
                encoder.encodeBoolean(i % 3 == 0);
            }
            encoder.close();

            final byte[] encoded = output.toByteArray();
            assertFlags(value, flags, new ByteArrayInputStream(encoded));
            assertFlags(value, flags, new RecordingStream(encoded));
        }
    }

    /**
     * Reads the data that follows the flags first, which must not overwrite
     * them, and then the flags.
     */
    private static void assertFlags(final String value, final int flags, final InputStream input)
            throws MALException {
        SplitBinaryDecoder decoder = new SplitBinaryDecoder(input, null);
        assertEquals(value, decoder.decodeString());
        int wrong = 0;
        for (int i = 0; i < flags; i++) {
            if (decoder.decodeBoolean() != (i % 3 == 0)) {
                wrong++;
            }
        }
        assertEquals("Wrong flags of " + flags, 0, wrong);
    }

    @Test
    public void aListWithTooManyEntriesIsRefused() {
        // A NULL entry of a heterogeneous list is one byte with the value 0
        final byte[] entries = new byte[MAX_ENTRIES + 1];
        assertRefused(new FixedBinaryDecoder(join(fixed32(MAX_ENTRIES + 1), entries), null, false),
                decoder -> new HeterogeneousList().decode(decoder));
        assertRefused(new FixedBinaryDecoder(join(fixed32(MAX_ENTRIES + 1), entries), null, false),
                decoder -> new UOctetList().decode(decoder));
        // The largest number that the field can hold, and no entries
        assertRefused(new FixedBinaryDecoder(fixed32(-1), null, false),
                decoder -> new HeterogeneousList().decode(decoder));
    }

    private static void assertRefused(final MALDecoder decoder, final Field list) {
        try {
            list.decode(decoder);
            fail("Decoded a list with too many entries");
        } catch (MALException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("list size is too big"));
        }
    }

    @Test
    public void aListWithTheMostEntriesIsDecoded() throws MALException {
        final byte[] encoded = join(fixed32(MAX_ENTRIES), new byte[MAX_ENTRIES]);
        HeterogeneousList heterogeneous = new HeterogeneousList();
        heterogeneous.decode(new FixedBinaryDecoder(encoded, null, false));
        assertEquals(MAX_ENTRIES, heterogeneous.size());

        UOctetList homogeneous = new UOctetList();
        homogeneous.decode(new FixedBinaryDecoder(encoded, null, false));
        assertEquals(MAX_ENTRIES, homogeneous.size());
    }

    @Test
    public void fixedIntegerSurvivesShortReads() throws MALException {
        FixedBinaryDecoder decoder = new FixedBinaryDecoder(
                fragmented(new byte[]{1, 35, 69, 103, 42}, 1), null, false);
        assertEquals(Integer.valueOf(0x01234567), decoder.decodeInteger());
        assertEquals(Byte.valueOf((byte) 42), decoder.decodeOctet());
    }

    @Test
    public void variableStringSurvivesShortReads() throws MALException {
        VariableBinaryDecoder decoder = new VariableBinaryDecoder(
                fragmented(new byte[]{5, 'h', 'e', 'l', 'l', 'o', 42}, 2), null);
        assertEquals("hello", decoder.decodeString());
        assertEquals(Byte.valueOf((byte) 42), decoder.decodeOctet());
    }

    @Test
    public void largeReadSurvivesShortReads() throws MALException {
        byte[] data = new byte[BaseBinaryDecoder.BLOCK_SIZE + 17];
        for (int i = 0; i < data.length; ++i) {
            data[i] = (byte) i;
        }
        BaseBinaryDecoder.BaseBinaryInputReader reader =
                new BaseBinaryDecoder.BaseBinaryInputReader(fragmented(data, 37), null, 0, 0);
        assertArrayEquals(data, reader.directGetBytes(data.length));
    }

    @Test
    public void compactionPreservesUnreadBytes() throws MALException {
        byte[] buffered = new byte[]{99, 99, 1, 2};
        BaseBinaryDecoder.BaseBinaryInputReader reader =
                new BaseBinaryDecoder.BaseBinaryInputReader(
                        fragmented(new byte[]{3, 4, 5}, 1), buffered, 2, 4);
        assertArrayEquals(new byte[]{1, 2, 3, 4}, reader.directGetBytes(4));
        assertEquals(5, reader.get8());
    }

    @Test(expected = MALException.class)
    public void truncatedStreamIsRejected() throws MALException {
        FixedBinaryDecoder decoder = new FixedBinaryDecoder(
                fragmented(new byte[]{1, 2, 3}, 1), null, false);
        decoder.decodeInteger();
    }

    @Test(expected = MALException.class)
    public void truncatedArrayIsRejected() throws MALException {
        BaseBinaryDecoder.BaseBinaryInputReader reader =
                new BaseBinaryDecoder.BaseBinaryInputReader(null, new byte[]{1, 2}, 0, 2);
        reader.directGetBytes(3);
    }

    @Test(expected = MALException.class)
    public void unusedArrayCapacityIsNotDecoded() throws MALException {
        BaseBinaryDecoder.BaseBinaryInputReader reader =
                new BaseBinaryDecoder.BaseBinaryInputReader(null, new byte[]{1, 2, 99, 99}, 0, 2);
        reader.directGetBytes(3);
    }

    @Test
    public void bufferedReadPreservesOffset() throws MALException {
        BaseBinaryDecoder.BaseBinaryInputReader reader =
                new BaseBinaryDecoder.BaseBinaryInputReader(null, new byte[]{99, 1, 2, 3}, 1, 4);
        assertArrayEquals(new byte[]{1, 2}, reader.directGetBytes(2));
        assertEquals(3, reader.get8());
    }

    @Test
    public void splitBitStoreSurvivesBufferGrowth() throws MALException {
        String value = new String(new char[BaseBinaryDecoder.BLOCK_SIZE + 9]).replace('\0', 'x');
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        SplitBinaryEncoder encoder = new SplitBinaryEncoder(output, null);
        encoder.encodeBoolean(true);
        encoder.encodeString(value);
        encoder.encodeBoolean(false);
        encoder.encodeNullableString(null);
        encoder.close();

        SplitBinaryDecoder decoder = new SplitBinaryDecoder(fragmented(output.toByteArray(), 31), null);
        assertTrue(decoder.decodeBoolean());
        assertEquals(value, decoder.decodeString());
        assertFalse(decoder.decodeBoolean());
        assertNull(decoder.decodeNullableString());
    }

    @Test(expected = MALException.class, timeout = 1000)
    public void streamWithoutProgressIsRejected() throws MALException {
        ByteArrayInputStream input = new ByteArrayInputStream(new byte[]{1}) {
            @Override
            public synchronized int read(byte[] buffer, int offset, int length) {
                return 0;
            }
        };
        new FixedBinaryDecoder(input, null, false).decodeInteger();
    }

    @Test
    public void streamFailurePreservesCause() {
        final IOException failure = new IOException("read failed");
        InputStream input = new InputStream() {
            @Override
            public int read() throws IOException {
                throw failure;
            }
        };
        try {
            new FixedBinaryDecoder(input, null, false).decodeInteger();
            fail("Expected the stream failure to be reported");
        } catch (MALException ex) {
            assertSame(failure, ex.getCause());
        }
    }
}

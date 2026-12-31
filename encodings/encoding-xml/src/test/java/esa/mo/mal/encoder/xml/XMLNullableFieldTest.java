/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Encoder - XML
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
package esa.mo.mal.encoder.xml;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Duration;
import org.ccsds.moims.mo.mal.structures.FineTime;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.ULong;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/**
 * Tests that the attributes arrive as they were sent, in the fields that can be
 * NULL and in the others, and that both have the format of CCSDS 524.3-B-1.
 */
public class XMLNullableFieldTest {

    // 2026-12-31T23:59:59.123456789
    private static final long NANOSECONDS = 1798761599123456789L;

    @Test
    public void theAttributesArriveInBothKindsOfFields() throws MALException {
        assertArrives(XMLStreamWriter::encodeBlob, XMLStreamReader::decodeBlob,
                XMLStreamWriter::encodeNullableBlob, XMLStreamReader::decodeNullableBlob,
                new Blob(new byte[]{1, -1}), new Blob(new byte[0]));
        assertArrives(XMLStreamWriter::encodeBoolean, XMLStreamReader::decodeBoolean,
                XMLStreamWriter::encodeNullableBoolean, XMLStreamReader::decodeNullableBoolean,
                true, false);
        assertArrives(XMLStreamWriter::encodeDouble, XMLStreamReader::decodeDouble,
                XMLStreamWriter::encodeNullableDouble, XMLStreamReader::decodeNullableDouble,
                0.1, -1e300);
        assertArrives(XMLStreamWriter::encodeFloat, XMLStreamReader::decodeFloat,
                XMLStreamWriter::encodeNullableFloat, XMLStreamReader::decodeNullableFloat,
                0.1f, -1e30f);
        assertArrives(XMLStreamWriter::encodeOctet, XMLStreamReader::decodeOctet,
                XMLStreamWriter::encodeNullableOctet, XMLStreamReader::decodeNullableOctet,
                (byte) 0, Byte.MIN_VALUE);
        assertArrives(XMLStreamWriter::encodeUOctet, XMLStreamReader::decodeUOctet,
                XMLStreamWriter::encodeNullableUOctet, XMLStreamReader::decodeNullableUOctet,
                new UOctet(0), new UOctet(255));
        assertArrives(XMLStreamWriter::encodeShort, XMLStreamReader::decodeShort,
                XMLStreamWriter::encodeNullableShort, XMLStreamReader::decodeNullableShort,
                (short) 0, Short.MIN_VALUE);
        assertArrives(XMLStreamWriter::encodeUShort, XMLStreamReader::decodeUShort,
                XMLStreamWriter::encodeNullableUShort, XMLStreamReader::decodeNullableUShort,
                new UShort(0), new UShort(65535));
        assertArrives(XMLStreamWriter::encodeInteger, XMLStreamReader::decodeInteger,
                XMLStreamWriter::encodeNullableInteger, XMLStreamReader::decodeNullableInteger,
                0, Integer.MIN_VALUE);
        assertArrives(XMLStreamWriter::encodeUInteger, XMLStreamReader::decodeUInteger,
                XMLStreamWriter::encodeNullableUInteger, XMLStreamReader::decodeNullableUInteger,
                new UInteger(0), new UInteger(4294967295L));
        assertArrives(XMLStreamWriter::encodeLong, XMLStreamReader::decodeLong,
                XMLStreamWriter::encodeNullableLong, XMLStreamReader::decodeNullableLong,
                0L, Long.MIN_VALUE);
        assertArrives(XMLStreamWriter::encodeULong, XMLStreamReader::decodeULong,
                XMLStreamWriter::encodeNullableULong, XMLStreamReader::decodeNullableULong,
                new ULong(BigInteger.ZERO), new ULong(new BigInteger("18446744073709551615")));
        assertArrives(XMLStreamWriter::encodeString, XMLStreamReader::decodeString,
                XMLStreamWriter::encodeNullableString, XMLStreamReader::decodeNullableString,
                "", "text");
        assertArrives(XMLStreamWriter::encodeIdentifier, XMLStreamReader::decodeIdentifier,
                XMLStreamWriter::encodeNullableIdentifier,
                XMLStreamReader::decodeNullableIdentifier,
                new Identifier(""), new Identifier("name"));
    }

    @Test
    public void theTimesArriveInBothKindsOfFields() throws MALException {
        assertArrives(XMLStreamWriter::encodeTime, XMLStreamReader::decodeTime,
                XMLStreamWriter::encodeNullableTime, XMLStreamReader::decodeNullableTime,
                new Time(0), new Time(-1), new Time(NANOSECONDS / 1000000));
        assertArrives(XMLStreamWriter::encodeFineTime, XMLStreamReader::decodeFineTime,
                XMLStreamWriter::encodeNullableFineTime, XMLStreamReader::decodeNullableFineTime,
                new FineTime(0), new FineTime(-1), new FineTime(NANOSECONDS),
                new FineTime(NANOSECONDS / 1000000000 * 1000000000 - 1));
        assertArrives(XMLStreamWriter::encodeDuration, XMLStreamReader::decodeDuration,
                XMLStreamWriter::encodeNullableDuration, XMLStreamReader::decodeNullableDuration,
                new Duration(0), new Duration(0.1), new Duration(1.001), new Duration(-1.5),
                new Duration(1e-9), new Duration(86400), new Duration(1e11));
    }

    /**
     * The longest one that is written has 2^63 - 1 seconds.
     */
    @Test
    public void aDurationThatIsTooLongArrivesAsTheLongestOne() throws MALException {
        final XMLStreamReader reader = reader(written(writer -> {
            writer.encodeDuration(new Duration(Double.MAX_VALUE));
            writer.encodeNullableDuration(new Duration(-Double.MAX_VALUE));
        }));
        assertEquals(new Duration(Long.MAX_VALUE), reader.decodeDuration());
        assertEquals(new Duration(Long.MIN_VALUE), reader.decodeNullableDuration());
    }

    @Test
    public void aURIArrivesUnchanged() throws MALException {
        assertArrives(XMLStreamWriter::encodeURI, XMLStreamReader::decodeURI,
                XMLStreamWriter::encodeNullableURI, XMLStreamReader::decodeNullableURI,
                new URI("malhttp://127.0.0.1:1/a%20b+c%2Fd?e=%C3%A9&f=100%"), new URI("a+b"),
                new URI("maltcp://127.0.0.1:1024-Directory"), new URI(""));
    }

    /**
     * The formats of xsd:duration (5.10) and xsd:dateTime (5.23.2 and 5.24.3).
     */
    @Test
    public void bothKindsOfFieldsHaveTheFormatOfTheStandard() throws MALException {
        final String time = "<Time>2026-12-31T23:59:59.123</Time>";
        final String fineTime = "<FineTime>2026-12-31T23:59:59.123456789</FineTime>";
        final String duration = "<Duration>PT1M1.5S</Duration>";
        final Time milliseconds = new Time(NANOSECONDS / 1000000);

        assertWritten(time, writer -> writer.encodeTime(milliseconds));
        assertWritten(time, writer -> writer.encodeNullableTime(milliseconds));
        assertWritten(fineTime, writer -> writer.encodeFineTime(new FineTime(NANOSECONDS)));
        assertWritten(fineTime, writer -> writer.encodeNullableFineTime(
                new FineTime(NANOSECONDS)));
        assertWritten(duration, writer -> writer.encodeDuration(new Duration(61.5)));
        assertWritten(duration, writer -> writer.encodeNullableDuration(new Duration(61.5)));
    }

    /**
     * Older versions wrote it in the fields that can be NULL.
     */
    @Test
    public void aFineTimeAsANumberIsStillRead() throws MALException {
        final XMLStreamReader reader = reader(("<malxml:Body"
                + " xmlns:malxml=\"http://www.ccsds.org/schema/malxml/MAL\"><FineTime>"
                + NANOSECONDS + "</FineTime><FineTime>-1</FineTime></malxml:Body>")
                .getBytes(StandardCharsets.UTF_8));
        assertEquals(new FineTime(NANOSECONDS), reader.decodeNullableFineTime());
        assertEquals(new FineTime(-1), reader.decodeNullableFineTime());
    }

    /**
     * Writes the values, each followed by a NULL in the fields that can have
     * it, and reads them again.
     */
    @SafeVarargs
    private static <T> void assertArrives(final Writing<T> write, final Reading<T> read,
            final Writing<T> writeNullable, final Reading<T> readNullable, final T... values)
            throws MALException {
        final XMLStreamReader reader = reader(written(writer -> {
            for (final T value : values) {
                write.to(writer, value);
                writeNullable.to(writer, value);
                writeNullable.to(writer, null);
            }
        }));
        for (final T value : List.of(values)) {
            final String type = value.getClass().getSimpleName();
            assertEquals(type, value, read.from(reader));
            assertEquals("Nullable " + type, value, readNullable.from(reader));
            assertNull("Nullable " + type, readNullable.from(reader));
        }
    }

    private static void assertWritten(final String expected, final Content content)
            throws MALException {
        final String document = new String(written(content), StandardCharsets.UTF_8);
        assertTrue(document, document.contains(expected));
    }

    private static byte[] written(final Content content) throws MALException {
        final ByteArrayOutputStream document = new ByteArrayOutputStream();
        final XMLStreamWriter writer = new XMLStreamWriter(document);
        content.writeTo(writer);
        writer.close();
        return document.toByteArray();
    }

    private static XMLStreamReader reader(final byte[] document) {
        return new XMLStreamReader(new ByteArrayInputStream(document));
    }

    /**
     * Writes a value.
     */
    @FunctionalInterface
    private interface Writing<T> {

        void to(XMLStreamWriter writer, T value) throws MALException;
    }

    /**
     * Reads a value.
     */
    @FunctionalInterface
    private interface Reading<T> {

        T from(XMLStreamReader reader) throws MALException;
    }

    /**
     * Writes the content of a document.
     */
    @FunctionalInterface
    private interface Content {

        void writeTo(XMLStreamWriter writer) throws MALException;
    }
}

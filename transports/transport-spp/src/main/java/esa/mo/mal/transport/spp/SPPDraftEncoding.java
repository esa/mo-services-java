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

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import org.ccsds.moims.mo.mal.MALDecoder;
import org.ccsds.moims.mo.mal.MALEncoder;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.Attribute;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Duration;
import org.ccsds.moims.mo.mal.structures.FineTime;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.IdentifierList;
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

/**
 * The encoding of the secondary header fields of CCSDS 524.1-W-2 (draft 0.1),
 * section 4, with the out-of-band parameter VARINT_SUPPORTED false and without
 * an Identifier dictionary: integers have their full fixed width, most
 * significant octet first.
 *
 * <p>
 * The octets pass through the header stream's encoder and decoder one at a
 * time; MAL::Time, MAL::FineTime and MAL::Duration are encoded by that encoder,
 * so that their time code formats are the ones configured for the stream (the
 * out-of-band parameters TIME_CODE_FORMAT, FINE_TIME_CODE_FORMAT and
 * DURATION_CODE_FORMAT).
 *
 * <p>
 * Supported: the Attribute types, MAL::Identifier, MAL::Blob, and the
 * homogeneous List&lt;MAL::NamedValue&gt; of the Supplements field. A
 * MAL::ObjectRef is encoded as its domain, key and object version (4.25); its
 * type is not encoded, so a decoded ObjectRef has none.
 */
final class SPPDraftEncoding {

    private SPPDraftEncoding() {
    }

    /**
     * Writes the octets of the header through a MAL encoder and counts them.
     */
    static final class Writer {

        private final MALEncoder encoder;
        private int count;

        /**
         * @param encoder The header stream's encoder.
         */
        Writer(final MALEncoder encoder) {
            this.encoder = encoder;
        }

        /**
         * @return The number of octets written by this writer, without those
         * of the time fields.
         */
        int count() {
            return count;
        }

        void u8(final int value) throws MALException {
            encoder.encodeOctet((byte) value);
            count++;
        }

        void u16(final int value) throws MALException {
            u8(value >>> 8);
            u8(value);
        }

        void u32(final long value) throws MALException {
            u16((int) (value >>> 16));
            u16((int) value);
        }

        void u64(final long value) throws MALException {
            u32(value >>> 32);
            u32(value);
        }

        void octets(final byte[] value) throws MALException {
            for (final byte octet : value) {
                u8(octet);
            }
        }

        /**
         * Writes a MAL::Identifier (4.12): its octet count as an Integer, then
         * its UTF-8 octets. A null value is written as the empty Identifier.
         */
        void identifier(final Identifier value) throws MALException {
            final String text = (value == null) ? null : value.getValue();
            final byte[] utf8 = (text == null) ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
            u32(utf8.length);
            octets(utf8);
        }

        /**
         * Writes a MAL::String (4.21): its octet count as a UInteger, then its
         * UTF-8 octets.
         */
        void string(final String value) throws MALException {
            final byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
            u32(utf8.length);
            octets(utf8);
        }

        /**
         * Writes a MAL::Blob (4.7): its octet count as a ULong, then its
         * octets.
         */
        void blob(final Blob value) throws MALException {
            final byte[] octets = value.getValue();
            u64(octets.length);
            octets(octets);
        }

        /**
         * Writes the Supplements field: a homogeneous List&lt;MAL::NamedValue&gt;
         * (4.5), each entry a Composite (4.4) of its name, an Identifier, and its
         * value, a nullable (4.6) Attribute (4.2.1).
         *
         * @param supplements The supplements.
         * @throws MALException If an entry is null, as the list encoding has
         * no presence flag for its elements.
         */
        void supplements(final NamedValueList supplements) throws MALException {
            u32(supplements.size());
            for (final NamedValue entry : supplements) {
                if (entry == null) {
                    throw new MALException("A null entry of the supplements cannot be encoded");
                }
                identifier(entry.getName());
                nullableAttribute(entry.getValue());
            }
        }

        private void nullableAttribute(final Attribute value) throws MALException {
            final boolean present = (value != null)
                    && !((value instanceof Union) && ((Union) value).isNull());
            u8(present ? 1 : 0);
            if (present) {
                attribute(value);
            }
        }

        /**
         * Writes an element whose declared type is MAL::Attribute (4.2.1): its
         * Attribute Tag, the short form part less one, then its value.
         */
        private void attribute(final Attribute value) throws MALException {
            final int shortForm = value.getTypeId().getSFP();
            u8(shortForm - 1);
            switch (shortForm) {
                case Attribute._BLOB_TYPE_SHORT_FORM:
                    blob((Blob) value);
                    break;
                case Attribute._BOOLEAN_TYPE_SHORT_FORM:
                    u8(((Union) value).getBooleanValue() ? 1 : 0);
                    break;
                case Attribute._DURATION_TYPE_SHORT_FORM:
                    encoder.encodeDuration((Duration) value);
                    break;
                case Attribute._FLOAT_TYPE_SHORT_FORM:
                    u32(Float.floatToIntBits(((Union) value).getFloatValue()));
                    break;
                case Attribute._DOUBLE_TYPE_SHORT_FORM:
                    u64(Double.doubleToLongBits(((Union) value).getDoubleValue()));
                    break;
                case Attribute._IDENTIFIER_TYPE_SHORT_FORM:
                    identifier((Identifier) value);
                    break;
                case Attribute._OCTET_TYPE_SHORT_FORM:
                    u8(((Union) value).getOctetValue());
                    break;
                case Attribute._UOCTET_TYPE_SHORT_FORM:
                    u8(((UOctet) value).getValue());
                    break;
                case Attribute._SHORT_TYPE_SHORT_FORM:
                    u16(((Union) value).getShortValue());
                    break;
                case Attribute._USHORT_TYPE_SHORT_FORM:
                    u16(((UShort) value).getValue());
                    break;
                case Attribute._INTEGER_TYPE_SHORT_FORM:
                    u32(((Union) value).getIntegerValue());
                    break;
                case Attribute._UINTEGER_TYPE_SHORT_FORM:
                    u32(((UInteger) value).getValue());
                    break;
                case Attribute._LONG_TYPE_SHORT_FORM:
                    u64(((Union) value).getLongValue());
                    break;
                case Attribute._ULONG_TYPE_SHORT_FORM:
                    u64(((ULong) value).getValue().longValue());
                    break;
                case Attribute._STRING_TYPE_SHORT_FORM:
                    string(((Union) value).getStringValue());
                    break;
                case Attribute._TIME_TYPE_SHORT_FORM:
                    encoder.encodeTime((Time) value);
                    break;
                case Attribute._FINETIME_TYPE_SHORT_FORM:
                    encoder.encodeFineTime((FineTime) value);
                    break;
                case Attribute._URI_TYPE_SHORT_FORM:
                    string(((URI) value).getValue());
                    break;
                case Attribute._OBJECTREF_TYPE_SHORT_FORM:
                    objectRef((ObjectRef<?>) value);
                    break;
                default:
                    throw new MALException("Unknown attribute type: " + shortForm);
            }
        }

        /**
         * Writes a MAL::ObjectRef (4.25): its domain, a homogeneous
         * List&lt;Identifier&gt;, its key and its object version.
         */
        private void objectRef(final ObjectRef<?> value) throws MALException {
            final IdentifierList domain = value.getDomain();
            u32(domain.size());
            for (final Identifier part : domain) {
                identifier(part);
            }
            identifier(value.getKey());
            u32(value.getObjectVersion().getValue());
        }
    }

    /**
     * Reads the octets of the header through a MAL decoder.
     */
    static final class Reader {

        private static final BigInteger UNSIGNED_64 = BigInteger.ONE.shiftLeft(64);
        private final MALDecoder decoder;

        /**
         * @param decoder The header stream's decoder.
         */
        Reader(final MALDecoder decoder) {
            this.decoder = decoder;
        }

        int u8() throws MALException {
            return decoder.decodeOctet() & 0xFF;
        }

        int u16() throws MALException {
            return (u8() << 8) | u8();
        }

        long u32() throws MALException {
            return ((long) u16() << 16) | u16();
        }

        long u64() throws MALException {
            return (u32() << 32) | u32();
        }

        byte[] octets(final long length) throws MALException {
            if (length < 0 || length > Integer.MAX_VALUE) {
                throw new MALException("Invalid length in the secondary header: " + length);
            }
            // The sender declares the length, so the memory grows with the octets
            final ByteArrayOutputStream value = new ByteArrayOutputStream();
            for (int i = 0; i < length; i++) {
                value.write(u8());
            }
            return value.toByteArray();
        }

        /**
         * Reads a MAL::Identifier (4.12). A negative length is a dictionary
         * index, which is not supported without an Identifier dictionary.
         */
        Identifier identifier() throws MALException {
            final int length = (int) u32();
            if (length < 0) {
                throw new MALException("The Identifier is a dictionary index (" + length
                        + "), but no Identifier dictionary is configured");
            }
            return new Identifier(new String(octets(length), StandardCharsets.UTF_8));
        }

        String string() throws MALException {
            return new String(octets(u32()), StandardCharsets.UTF_8);
        }

        Blob blob() throws MALException {
            return new Blob(octets(u64()));
        }

        /**
         * Reads the Supplements field (see {@link Writer#supplements}).
         */
        NamedValueList supplements() throws MALException {
            final long size = u32();
            final NamedValueList supplements = new NamedValueList();
            for (long i = 0; i < size; i++) {
                final Identifier name = identifier();
                final Attribute value = (u8() != 0) ? attribute() : null;
                supplements.add(new NamedValue(name, value));
            }
            return supplements;
        }

        private Attribute attribute() throws MALException {
            final int shortForm = u8() + 1;
            switch (shortForm) {
                case Attribute._BLOB_TYPE_SHORT_FORM:
                    return blob();
                case Attribute._BOOLEAN_TYPE_SHORT_FORM:
                    return new Union(u8() != 0);
                case Attribute._DURATION_TYPE_SHORT_FORM:
                    return decoder.decodeDuration();
                case Attribute._FLOAT_TYPE_SHORT_FORM:
                    return new Union(Float.intBitsToFloat((int) u32()));
                case Attribute._DOUBLE_TYPE_SHORT_FORM:
                    return new Union(Double.longBitsToDouble(u64()));
                case Attribute._IDENTIFIER_TYPE_SHORT_FORM:
                    return identifier();
                case Attribute._OCTET_TYPE_SHORT_FORM:
                    return new Union((byte) u8());
                case Attribute._UOCTET_TYPE_SHORT_FORM:
                    return new UOctet((short) u8());
                case Attribute._SHORT_TYPE_SHORT_FORM:
                    return new Union((short) u16());
                case Attribute._USHORT_TYPE_SHORT_FORM:
                    return new UShort(u16());
                case Attribute._INTEGER_TYPE_SHORT_FORM:
                    return new Union((int) u32());
                case Attribute._UINTEGER_TYPE_SHORT_FORM:
                    return new UInteger(u32());
                case Attribute._LONG_TYPE_SHORT_FORM:
                    return new Union(u64());
                case Attribute._ULONG_TYPE_SHORT_FORM:
                    final long bits = u64();
                    final BigInteger value = BigInteger.valueOf(bits);
                    return new ULong((bits < 0) ? value.add(UNSIGNED_64) : value);
                case Attribute._STRING_TYPE_SHORT_FORM:
                    return new Union(string());
                case Attribute._TIME_TYPE_SHORT_FORM:
                    return decoder.decodeTime();
                case Attribute._FINETIME_TYPE_SHORT_FORM:
                    return decoder.decodeFineTime();
                case Attribute._URI_TYPE_SHORT_FORM:
                    return new URI(string());
                case Attribute._OBJECTREF_TYPE_SHORT_FORM:
                    return objectRef();
                default:
                    throw new MALException("Unknown attribute tag in the supplements: "
                            + (shortForm - 1));
            }
        }

        private ObjectRef<?> objectRef() throws MALException {
            final long parts = u32();
            final IdentifierList domain = new IdentifierList();
            for (long i = 0; i < parts; i++) {
                domain.add(identifier());
            }
            final Identifier key = identifier();
            return new ObjectRef<>(domain, null, key, new UInteger(u32()));
        }
    }
}

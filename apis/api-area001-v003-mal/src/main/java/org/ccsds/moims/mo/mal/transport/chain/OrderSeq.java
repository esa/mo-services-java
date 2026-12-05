/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO MAL Java API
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
package org.ccsds.moims.mo.mal.transport.chain;

import org.ccsds.moims.mo.mal.structures.Attribute;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.NamedValue;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.UShort;

/**
 * The ordering sequence number carried in the MAL header {@link NamedValueList
 * supplements} when ordering is enabled — a transport-agnostic replacement for
 * relying on any binding's own framing (TCP connection order, SPP segment
 * counters, the MAL transaction id, which guarantees uniqueness but not order).
 *
 * <p>
 * It is a <b>16-bit {@link UShort}</b> (0..65535), assigned by the sender per
 * ordered <em>flow</em> and read by the receiver to reorder per flow; a 65 536-
 * deep window before wrap, compared modulo the window. Unlike the priority
 * supplement there is no omittable default: the number is present exactly when
 * ordering is enabled for the message, and absent otherwise.
 */
public final class OrderSeq {

    /**
     * The supplement key under which the ordering sequence is carried.
     */
    public static final Identifier KEY = new Identifier("orderSeq");

    /**
     * The modulus of the sequence space (2^16); the counter wraps at this value.
     */
    public static final int MODULUS = 0x1_0000;

    private OrderSeq() {
    }

    /**
     * Reads the ordering sequence from the supplements.
     *
     * @param supplements The header supplements, or null.
     * @return The sequence number, or null if none is present (ordering not in
     * use for this message) or the stored value is not a {@link UShort}.
     */
    public static UShort read(final NamedValueList supplements) {
        if (supplements == null) {
            return null;
        }
        for (final NamedValue entry : supplements) {
            if (entry != null && KEY.equals(entry.getName())) {
                final Attribute value = entry.getValue();
                return (value instanceof UShort) ? (UShort) value : null;
            }
        }
        return null;
    }

    /**
     * @param supplements The header supplements, or null.
     * @return True if an ordering sequence is present.
     */
    public static boolean isPresent(final NamedValueList supplements) {
        return read(supplements) != null;
    }

    /**
     * Writes the ordering sequence to the supplements, replacing any existing
     * one.
     *
     * @param supplements The header supplements. Must not be null.
     * @param sequence The sequence number. Must not be null.
     */
    public static void write(final NamedValueList supplements, final UShort sequence) {
        if (supplements == null) {
            throw new IllegalArgumentException("supplements must not be null");
        }
        if (sequence == null) {
            throw new IllegalArgumentException("sequence must not be null");
        }
        for (int i = supplements.size() - 1; i >= 0; i--) {
            final NamedValue entry = supplements.get(i);
            if (entry != null && KEY.equals(entry.getName())) {
                supplements.remove(i);
            }
        }
        supplements.add(new NamedValue(KEY, sequence));
    }

    /**
     * Removes the ordering sequence from the supplements, if present; no other
     * entry is disturbed. The receiving ordering stage removes it once used, so
     * that ordering is invisible to the application.
     *
     * @param supplements The header supplements, or null.
     */
    public static void remove(final NamedValueList supplements) {
        if (supplements == null) {
            return;
        }
        for (int i = supplements.size() - 1; i >= 0; i--) {
            final NamedValue entry = supplements.get(i);
            if (entry != null && KEY.equals(entry.getName())) {
                supplements.remove(i);
            }
        }
    }

    /**
     * Wraps a monotonically increasing counter into the 16-bit sequence space.
     *
     * @param counter A non-negative monotonic counter.
     * @return The counter modulo 2^16, as a {@link UShort}.
     */
    public static UShort wrap(final long counter) {
        return new UShort((int) (counter & 0xFFFF));
    }
}

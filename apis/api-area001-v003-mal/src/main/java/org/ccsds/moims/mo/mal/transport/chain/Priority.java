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
import org.ccsds.moims.mo.mal.structures.UOctet;

/**
 * The message priority convention: a one-octet (0-255) value carried in the MAL
 * header {@link NamedValueList supplements}, so no wire change is needed.
 *
 * <p>
 * Priority is encoded <em>canonically</em>: the default, {@link #NORMAL}, is
 * never written to the supplements, so a message of normal priority is identical
 * on the wire to one that carries no priority at all. The read side is
 * <em>tolerant</em>: a missing (or malformed) priority supplement is read back
 * as {@link #NORMAL}. The named levels are reference points; any value in the
 * full 0-255 range is permitted.
 */
public final class Priority {

    /**
     * The supplement key under which the priority octet is carried.
     */
    public static final Identifier KEY = new Identifier("priority");

    /**
     * Low priority (background / bulk traffic).
     */
    public static final UOctet LOW = new UOctet((short) 64);

    /**
     * Normal priority: the default, and never written to the wire.
     */
    public static final UOctet NORMAL = new UOctet((short) 128);

    /**
     * High priority (time-sensitive traffic).
     */
    public static final UOctet HIGH = new UOctet((short) 192);

    /**
     * Control priority: reserved for control traffic such as the Heartbeat.
     */
    public static final UOctet CONTROL = new UOctet((short) 255);

    private Priority() {
    }

    /**
     * Reads the priority from the supplements, tolerantly.
     *
     * @param supplements The header supplements, or null.
     * @return The priority octet, or {@link #NORMAL} if none is present or the
     * stored value is not a {@link UOctet}.
     */
    public static UOctet read(final NamedValueList supplements) {
        if (supplements == null) {
            return NORMAL;
        }
        for (final NamedValue entry : supplements) {
            if (entry != null && KEY.equals(entry.getName())) {
                final Attribute value = entry.getValue();
                return (value instanceof UOctet) ? (UOctet) value : NORMAL;
            }
        }
        return NORMAL;
    }

    /**
     * Writes the priority to the supplements, canonically: any existing priority
     * entry is removed, and a new one is added only when {@code priority} is not
     * {@link #NORMAL}.
     *
     * @param supplements The header supplements. Must not be null.
     * @param priority The priority to encode. Must not be null.
     */
    public static void write(final NamedValueList supplements, final UOctet priority) {
        if (supplements == null) {
            throw new IllegalArgumentException("supplements must not be null");
        }
        if (priority == null) {
            throw new IllegalArgumentException("priority must not be null");
        }
        for (int i = supplements.size() - 1; i >= 0; i--) {
            final NamedValue entry = supplements.get(i);
            if (entry != null && KEY.equals(entry.getName())) {
                supplements.remove(i);
            }
        }
        if (!NORMAL.equals(priority)) {
            supplements.add(new NamedValue(KEY, priority));
        }
    }
}

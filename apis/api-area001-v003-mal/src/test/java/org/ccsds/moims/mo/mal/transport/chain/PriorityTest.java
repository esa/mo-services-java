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

import org.ccsds.moims.mo.mal.structures.NamedValue;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.UOctet;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/**
 * Tests the canonical-write / tolerant-read priority convention.
 */
public class PriorityTest {

    /**
     * A missing priority supplement reads back as NORMAL.
     */
    @Test
    public void absentPriorityReadsAsNormal() {
        assertEquals(Priority.NORMAL, Priority.read(new NamedValueList()));
        assertEquals(Priority.NORMAL, Priority.read(null));
    }

    /**
     * Writing NORMAL is canonical: nothing is added to the wire, so a NORMAL
     * message is indistinguishable from one carrying no priority.
     */
    @Test
    public void writingNormalAddsNothing() {
        final NamedValueList supplements = new NamedValueList();
        Priority.write(supplements, Priority.NORMAL);
        assertTrue("NORMAL must not be written to the supplements", supplements.isEmpty());
        assertEquals(Priority.NORMAL, Priority.read(supplements));
    }

    /**
     * A non-default priority is written and reads back unchanged.
     */
    @Test
    public void nonDefaultPriorityRoundTrips() {
        final NamedValueList supplements = new NamedValueList();
        Priority.write(supplements, Priority.HIGH);
        assertEquals(1, supplements.size());
        assertEquals(Priority.KEY, supplements.get(0).getName());
        assertEquals(Priority.HIGH, Priority.read(supplements));
    }

    /**
     * An arbitrary octet in the 0-255 range, not just the named levels, is
     * carried faithfully.
     */
    @Test
    public void arbitraryOctetRoundTrips() {
        final NamedValueList supplements = new NamedValueList();
        final UOctet custom = new UOctet((short) 200);
        Priority.write(supplements, custom);
        assertEquals(custom, Priority.read(supplements));
    }

    /**
     * Writing is idempotent and overwrites: repeated writes never accumulate
     * duplicate entries, and switching back to NORMAL clears the entry.
     */
    @Test
    public void writeOverwritesAndCanonicalisesBackToNormal() {
        final NamedValueList supplements = new NamedValueList();
        Priority.write(supplements, Priority.LOW);
        Priority.write(supplements, Priority.HIGH);
        assertEquals("Repeated writes must not accumulate entries", 1, supplements.size());
        assertEquals(Priority.HIGH, Priority.read(supplements));

        Priority.write(supplements, Priority.NORMAL);
        assertTrue("Writing NORMAL must clear the entry", supplements.isEmpty());
    }

    /**
     * A priority entry whose value is not a UOctet is tolerated: it reads back
     * as NORMAL rather than throwing.
     */
    @Test
    public void malformedPriorityReadsAsNormal() {
        final NamedValueList supplements = new NamedValueList();
        supplements.add(new NamedValue(Priority.KEY, new UInteger(5)));
        assertEquals(Priority.NORMAL, Priority.read(supplements));
    }
}

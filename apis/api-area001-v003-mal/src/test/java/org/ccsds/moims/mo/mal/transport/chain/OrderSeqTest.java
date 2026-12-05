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

import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.NamedValue;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.structures.Union;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/**
 * Tests the ordering-sequence supplement codec.
 */
public class OrderSeqTest {

    @Test
    public void absentReadsAsNull() {
        assertNull(OrderSeq.read(new NamedValueList()));
        assertNull(OrderSeq.read(null));
        assertFalse(OrderSeq.isPresent(new NamedValueList()));
    }

    @Test
    public void roundTrips() {
        final NamedValueList supplements = new NamedValueList();
        OrderSeq.write(supplements, new UShort(12345));
        assertEquals(1, supplements.size());
        assertEquals(OrderSeq.KEY, supplements.get(0).getName());
        assertTrue(OrderSeq.isPresent(supplements));
        assertEquals(new UShort(12345), OrderSeq.read(supplements));
    }

    @Test
    public void writeOverwritesWithoutDuplicating() {
        final NamedValueList supplements = new NamedValueList();
        OrderSeq.write(supplements, new UShort(1));
        OrderSeq.write(supplements, new UShort(2));
        assertEquals(1, supplements.size());
        assertEquals(new UShort(2), OrderSeq.read(supplements));
    }

    @Test
    public void removeLeavesTheOtherEntries() {
        final NamedValueList supplements = new NamedValueList();
        supplements.add(new NamedValue(new Identifier("before"), new Union("b")));
        OrderSeq.write(supplements, new UShort(7));
        supplements.add(new NamedValue(new Identifier("after"), new Union("a")));
        OrderSeq.remove(supplements);
        assertNull(OrderSeq.read(supplements));
        assertEquals(2, supplements.size());
        assertEquals(new Identifier("before"), supplements.get(0).getName());
        assertEquals(new Identifier("after"), supplements.get(1).getName());
        OrderSeq.remove(supplements); // absent: nothing changes
        OrderSeq.remove(null);
        assertEquals(2, supplements.size());
    }

    @Test
    public void wrapsAtSixteenBits() {
        assertEquals(new UShort(0), OrderSeq.wrap(0));
        assertEquals(new UShort(65535), OrderSeq.wrap(65535));
        assertEquals(new UShort(0), OrderSeq.wrap(65536));
        assertEquals(new UShort(1), OrderSeq.wrap(65537));
        assertEquals(65536, OrderSeq.MODULUS);
    }

    @Test
    public void malformedReadsAsNull() {
        final NamedValueList supplements = new NamedValueList();
        supplements.add(new NamedValue(OrderSeq.KEY, new UOctet((short) 5)));
        assertNull(OrderSeq.read(supplements));
    }
}

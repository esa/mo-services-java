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
package esa.mo.mal.impl.pubsub;

import org.ccsds.moims.mo.mal.structures.Attribute;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.IdentifierList;
import org.ccsds.moims.mo.mal.structures.NamedValue;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.NullableAttribute;
import org.ccsds.moims.mo.mal.structures.NullableAttributeList;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

/**
 * Tests the key values that a subscriber gets for its selected keys.
 */
public class UpdateKeyValuesTest {

    private static final UShort NUMBER = new UShort(1);

    @Test
    public void testGenerateNotifyKeyValues_AllKeysWithoutSelection() {
        assertEquals(values(new UShort(10), new UShort(20), new UShort(30)),
                updateOfThreeKeys().generateNotifyKeyValues(null));
    }

    @Test
    public void testGenerateNotifyKeyValues_SelectedKeysInTheirOrder() {
        assertEquals(values(new UShort(30), new UShort(10)),
                updateOfThreeKeys().generateNotifyKeyValues(names("K3", "K1")));
    }

    /**
     * A subscriber finds a value by the position of its name in the selected
     * keys, so an unknown key has a NULL in its place.
     */
    @Test
    public void testGenerateNotifyKeyValues_UnknownKeyIsNullInItsPlace() {
        assertEquals(values(new UShort(30), null, new UShort(10)),
                updateOfThreeKeys().generateNotifyKeyValues(names("K3", "unknown", "K1")));
    }

    private static UpdateKeyValues updateOfThreeKeys() {
        NamedValueList keyValues = new NamedValueList();
        keyValues.add(new NamedValue(new Identifier("K1"), new UShort(10)));
        keyValues.add(new NamedValue(new Identifier("K2"), new UShort(20)));
        keyValues.add(new NamedValue(new Identifier("K3"), new UShort(30)));
        return new UpdateKeyValues(null, NUMBER, NUMBER, NUMBER, keyValues);
    }

    private static IdentifierList names(String... names) {
        IdentifierList list = new IdentifierList();
        for (String name : names) {
            list.add(new Identifier(name));
        }
        return list;
    }

    private static NullableAttributeList values(Attribute... values) {
        NullableAttributeList list = new NullableAttributeList();
        for (Attribute value : values) {
            list.add(new NullableAttribute(value));
        }
        return list;
    }
}

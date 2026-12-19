/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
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
package org.ccsds.moims.mo.mal;

import org.ccsds.moims.mo.mal.structures.Attribute;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.IdentifierList;
import org.ccsds.moims.mo.mal.structures.UShort;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import org.junit.Test;

/**
 * Tests that a PUB-SUB operation describes its subscription keys.
 */
public class MALPubSubOperationTest {

    private static final ServiceKey SERVICE_KEY = new ServiceKey(1000, 1, new UShort(1));

    private static final OperationField[] UPDATE = new OperationField[]{
        new OperationField("outputStream", true, Attribute.STRING_SHORT_FORM, "The output.")
    };

    private static final OperationField[] KEYS = new OperationField[]{
        new OperationField("appName", false, Attribute.IDENTIFIER_SHORT_FORM, "The name of the App."),
        new OperationField("appId", false, Attribute.LONG_SHORT_FORM, "The id of the App.")
    };

    private static MALPubSubOperation operation(OperationField[] keys) {
        return new MALPubSubOperation(SERVICE_KEY, new UShort(1), new Identifier("monitor"),
                new UShort(1), UPDATE, keys, "A monitoring operation.");
    }

    /**
     * The keys are returned with their names and types, in the order given.
     */
    @Test
    public void theSubscriptionKeysAreReturnedInOrder() {
        OperationField[] keys = operation(KEYS).getSubscriptionKeys();

        assertEquals(2, keys.length);
        assertEquals("appName", keys[0].getFieldName());
        assertEquals(Attribute.IDENTIFIER_SHORT_FORM, keys[0].getTypeId());
        assertEquals("appId", keys[1].getFieldName());
        assertEquals(Attribute.LONG_SHORT_FORM, keys[1].getTypeId());
    }

    /**
     * The key names are given as a list, ready for the selected keys of a
     * subscription or the key names of a publisher.
     */
    @Test
    public void theKeyNamesAreGivenAsAList() {
        IdentifierList names = operation(KEYS).getSubscriptionKeyNames();

        assertEquals(2, names.size());
        assertEquals(new Identifier("appName"), names.get(0));
        assertEquals(new Identifier("appId"), names.get(1));
    }

    /**
     * An operation without keys has an empty list of keys, not a null one.
     */
    @Test
    public void anOperationWithoutKeysHasNone() {
        assertEquals(0, operation(null).getSubscriptionKeys().length);
        assertEquals(0, operation(null).getSubscriptionKeyNames().size());
    }

    /**
     * A caller cannot change the keys of the operation through the returned
     * array.
     */
    @Test
    public void theReturnedKeysAreACopy() {
        MALPubSubOperation op = operation(KEYS);
        OperationField[] keys = op.getSubscriptionKeys();
        keys[0] = null;

        assertNotSame(keys, op.getSubscriptionKeys());
        assertEquals("appName", op.getSubscriptionKeys()[0].getFieldName());
    }

    /**
     * The keys are not a stage: the notify stage still carries the
     * subscription identifier, the update header and the update fields.
     */
    @Test
    public void theNotifyStageIsUnchanged() {
        OperationField[] notify = operation(KEYS).getFieldsOnStage(MALPubSubOperation.NOTIFY_STAGE);

        assertEquals(3, notify.length);
        assertEquals("subscriptionId", notify[0].getFieldName());
        assertEquals("updateHeader", notify[1].getFieldName());
        assertEquals("outputStream", notify[2].getFieldName());
    }
}

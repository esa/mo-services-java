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
package esa.mo.mal.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.NamedValue;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.Union;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.Priority;
import org.junit.Test;

/**
 * The supplements of a reply: the request's priority, and nothing else of the
 * request's.
 */
public class MALSenderReplySupplementsTest {

    private static MALMessageHeader request(final NamedValueList supplements) {
        if (supplements == null) {
            return new MALMessageHeader();
        }
        return new MALMessageHeader(null, null, null, null, null, null, null, null, null,
                null, null, false, supplements);
    }

    @Test
    public void aReplyKeepsTheRequestPriority() {
        for (final UOctet priority : new UOctet[]{Priority.LOW, Priority.HIGH, Priority.CONTROL}) {
            final NamedValueList supplements = new NamedValueList();
            Priority.write(supplements, priority);
            final NamedValueList reply = MALSender.replySupplements(request(supplements));
            assertEquals(priority, Priority.read(reply));
            assertEquals(1, reply.size());
        }
    }

    @Test
    public void aReplyToANormalRequestCarriesNoPriority() {
        assertTrue(MALSender.replySupplements(request(new NamedValueList())).isEmpty());
    }

    @Test
    public void aReplyDoesNotEchoTheRequestOtherSupplements() {
        final NamedValueList supplements = new NamedValueList();
        supplements.add(new NamedValue(new Identifier("consumerOnly"), new Union("x")));
        Priority.write(supplements, Priority.HIGH);
        final NamedValueList reply = MALSender.replySupplements(request(supplements));
        assertEquals(1, reply.size());
        assertEquals(Priority.HIGH, Priority.read(reply));
    }

    @Test
    public void aRequestWithoutSupplementsGetsANormalReply() {
        assertTrue(MALSender.replySupplements(request(null)).isEmpty());
    }
}

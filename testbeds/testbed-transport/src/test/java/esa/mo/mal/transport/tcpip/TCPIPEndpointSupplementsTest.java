/* ----------------------------------------------------------------------------
 * Copyright (C) 2014      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO TCP/IP Transport Framework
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
package esa.mo.mal.transport.tcpip;

import esa.mo.mal.impl.transport.ChainTransport;
import java.util.HashMap;
import java.util.Map;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValue;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.chain.Priority;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Each outgoing message carries its own supplements: the endpoint's, plus the
 * ones given for the message (which were dropped before), a message entry
 * replacing an endpoint entry of the same name. A supplement written into one
 * message's header reaches neither other messages nor the endpoint.
 */
public class TCPIPEndpointSupplementsTest {

    private static final Identifier SHARED = new Identifier("shared");
    private static final Identifier ENDPOINT_ONLY = new Identifier("endpointOnly");
    private static final Identifier MESSAGE_ONLY = new Identifier("messageOnly");

    @BeforeClass
    public static void setUp() throws MALException {
        TestArea.register();
        System.setProperty("org.ccsds.moims.mo.mal.encoding.protocol.maltcp",
                "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory");
    }

    @Test
    public void messagesGetTheirOwnMergedSupplements() throws Exception {
        final Map<String, String> properties = new HashMap<String, String>();
        final ChainTransport transport = new ChainTransport("maltcp",
                new TCPIPBinding('/', true, properties), properties);
        try {
            final NamedValueList endpointSupplements = new NamedValueList();
            endpointSupplements.add(new NamedValue(SHARED, new Identifier("fromEndpoint")));
            endpointSupplements.add(new NamedValue(ENDPOINT_ONLY, new UInteger(1)));
            final MALEndpoint ep = transport.createEndpoint("ep", null, endpointSupplements);

            final NamedValueList given = new NamedValueList();
            given.add(new NamedValue(SHARED, new Identifier("fromMessage")));
            given.add(new NamedValue(MESSAGE_ONLY, new UInteger(2)));
            final MALMessage first = message(ep, given);
            final MALMessage second = message(ep, new NamedValueList());

            final NamedValueList s1 = first.getHeader().getSupplements();
            assertEquals("endpoint entries kept", new UInteger(1), valueOf(s1, ENDPOINT_ONLY));
            assertEquals("message entries no longer dropped", new UInteger(2),
                    valueOf(s1, MESSAGE_ONLY));
            assertEquals("message entry overrides endpoint entry", new Identifier("fromMessage"),
                    valueOf(s1, SHARED));
            assertEquals("no duplicate of the overridden entry", 3, s1.size());

            final NamedValueList s2 = second.getHeader().getSupplements();
            assertEquals(new Identifier("fromEndpoint"), valueOf(s2, SHARED));
            assertNull(valueOf(s2, MESSAGE_ONLY));

            assertNotSame("each message has its own list", s1, s2);
            assertNotSame("the endpoint's list is not handed out", endpointSupplements, s1);

            // Writing a supplement into one message (as the priority does)
            // changes only that message.
            Priority.write(s1, Priority.HIGH);
            assertEquals(Priority.HIGH, Priority.read(s1));
            assertEquals(Priority.NORMAL, Priority.read(s2));
            assertEquals(Priority.NORMAL, Priority.read(endpointSupplements));
            assertEquals(2, endpointSupplements.size());
        } finally {
            transport.close();
        }
    }

    private static MALMessage message(final MALEndpoint ep, final NamedValueList supplements)
            throws MALException {
        return ep.createMessage(new Blob(), new URI("maltcp://127.0.0.1:1234/peer"),
                new Time(System.currentTimeMillis()), InteractionType.REQUEST,
                MALRequestOperation.REQUEST_STAGE, 1L, new UShort(TestArea.AREA),
                new UShort(TestArea.SERVICE), new UShort(TestArea.REQUEST),
                new UOctet(TestArea.AREA_VERSION), false, supplements, null,
                new Identifier("q"), new UInteger(1));
    }

    private static Object valueOf(final NamedValueList list, final Identifier name) {
        for (final NamedValue entry : list) {
            if (name.equals(entry.getName())) {
                return entry.getValue();
            }
        }
        return null;
    }
}

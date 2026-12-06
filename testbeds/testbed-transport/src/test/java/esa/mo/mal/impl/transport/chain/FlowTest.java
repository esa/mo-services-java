/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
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
package esa.mo.mal.impl.transport.chain;

import java.util.HashMap;
import java.util.Map;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import org.junit.Test;

/**
 * Tests the value semantics of the flow key — equal fields give an equal flow,
 * any differing field gives a different flow, and it works as a map key.
 */
public class FlowTest {

    private static Flow flow(final String from, final String to, final int area,
            final int service, final int operation) {
        return new Flow(new URI(from), new URI(to), new UShort(area), new UShort(service),
                new UShort(operation));
    }

    @Test
    public void equalFieldsGiveEqualFlows() {
        final Flow a = flow("maltcp://a", "maltcp://b", 4, 1, 2);
        final Flow b = flow("maltcp://a", "maltcp://b", 4, 1, 2);
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
    }

    @Test
    public void differingAnyFieldGivesDifferentFlow() {
        final Flow base = flow("maltcp://a", "maltcp://b", 4, 1, 2);
        assertNotEquals(base, flow("maltcp://x", "maltcp://b", 4, 1, 2)); // from
        assertNotEquals(base, flow("maltcp://a", "maltcp://x", 4, 1, 2)); // to
        assertNotEquals(base, flow("maltcp://a", "maltcp://b", 9, 1, 2)); // area
        assertNotEquals(base, flow("maltcp://a", "maltcp://b", 4, 9, 2)); // service
        assertNotEquals(base, flow("maltcp://a", "maltcp://b", 4, 1, 9)); // operation
    }

    @Test
    public void worksAsMapKey() {
        final Map<Flow, Long> counters = new HashMap<Flow, Long>();
        counters.put(flow("maltcp://a", "maltcp://b", 4, 1, 2), 7L);
        assertEquals(Long.valueOf(7L),
                counters.get(flow("maltcp://a", "maltcp://b", 4, 1, 2)));
        assertEquals(null, counters.get(flow("maltcp://a", "maltcp://b", 4, 1, 3)));
    }
}

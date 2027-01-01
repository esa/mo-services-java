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
package esa.mo.mal.impl.transport;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Tests that the cache of routing parts is bounded: the URIs of received
 * messages are chosen by the peer.
 */
public class TransportAddressingTest {

    private static final String PREFIX = "maltcp://10.0.0.1:1024/";

    private final TransportAddressing addressing
            = new TransportAddressing("maltcp", "://", '/', '@', false);

    @Test
    public void theNumberOfCachedURIsIsBounded() {
        int largest = 0;
        for (int i = 0; i < 5 * TransportAddressing.MAX_CACHED_URIS; i++) {
            assertEquals("distinct" + i, addressing.getRoutingPart(PREFIX + "distinct" + i));
            largest = Math.max(largest, addressing.cachedRoutingPartCount());
        }

        assertEquals(TransportAddressing.MAX_CACHED_URIS, largest);
    }

    @Test
    public void aLongURIIsParsedButNotCached() {
        final String longest = "a".repeat(
                TransportAddressing.MAX_CACHED_URI_LENGTH - PREFIX.length());

        assertEquals(longest + "a", addressing.getRoutingPart(PREFIX + longest + "a"));
        assertEquals("A URI over the limit was cached", 0, addressing.cachedRoutingPartCount());

        assertEquals(longest, addressing.getRoutingPart(PREFIX + longest));
        assertEquals("A URI at the limit was not cached", 1, addressing.cachedRoutingPartCount());
    }

    @Test
    public void aRepeatedURIIsCachedOnce() {
        assertEquals("service", addressing.getRoutingPart(PREFIX + "service"));
        assertEquals("service", addressing.getRoutingPart(PREFIX + "service"));
        assertEquals(1, addressing.cachedRoutingPartCount());
    }
}

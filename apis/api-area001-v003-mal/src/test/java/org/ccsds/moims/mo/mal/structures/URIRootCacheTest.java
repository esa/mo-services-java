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
package org.ccsds.moims.mo.mal.structures;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Tests that the cache of root URIs is bounded: the URIs of received messages
 * are chosen by the peer.
 */
public class URIRootCacheTest {

    private static final String ROOT = "maltcp://10.0.0.1:1024";

    @Test
    public void theNumberOfCachedURIsIsBounded() {
        int largest = 0;
        for (int i = 0; i < 5 * URI.MAX_CACHED_URIS; i++) {
            assertEquals(ROOT, rootOf(ROOT + "/distinct" + i));
            largest = Math.max(largest, URI.cachedRootURICount());
        }

        assertTrue("The URIs were not cached", largest > 1);
        assertTrue("Cached URIs: " + largest, largest <= URI.MAX_CACHED_URIS);
    }

    @Test
    public void aLongURIIsParsedButNotCached() {
        final String prefix = ROOT + "/";
        final String longest = prefix + "a".repeat(URI.MAX_CACHED_URI_LENGTH - prefix.length());
        rootOf(ROOT + "/first");
        final int before = URI.cachedRootURICount();

        assertEquals(ROOT, rootOf(longest + "a"));
        assertEquals("A URI over the limit was cached", before, URI.cachedRootURICount());
    }

    private static String rootOf(final String uri) {
        return new URI(uri).getRootURI('/', 2);
    }
}

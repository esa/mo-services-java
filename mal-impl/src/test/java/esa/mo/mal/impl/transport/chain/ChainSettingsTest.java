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
package esa.mo.mal.impl.transport.chain;

import java.util.HashMap;
import java.util.Map;
import org.ccsds.moims.mo.mal.MALException;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.Test;

/**
 * Every chain setting is optional: unset properties take their defaults, set
 * ones are read under the transport's prefix, and invalid ones are rejected
 * with the property named.
 */
public class ChainSettingsTest {

    private static final String PREFIX = "org.ccsds.moims.mo.mal.transport.test.";

    private static ChainSettings parse(final String... pairs) throws MALException {
        final Map<String, String> properties = new HashMap<String, String>();
        for (int i = 0; i < pairs.length; i += 2) {
            properties.put(PREFIX + pairs[i], pairs[i + 1]);
        }
        return ChainSettings.parse(properties, PREFIX);
    }

    @Test
    public void nothingSetGivesTheDefaults() throws Exception {
        for (final ChainSettings settings : new ChainSettings[]{
            ChainSettings.parse(null, PREFIX), parse(), parse("egressbytes", " ")}) {
            assertFalse(settings.enabled());
            assertEquals(PriorityEgress.DEFAULT_FRAMES_PER_CLASS, settings.framesPerClass());
            assertEquals(PriorityEgress.DEFAULT_BYTES_PER_CLASS, settings.bytesPerClass());
            assertEquals(ChainSettings.DEFAULT_ADMISSION_TIMEOUT_MILLIS, settings.admissionTimeoutMillis());
        }
        assertEquals(32, PriorityEgress.DEFAULT_FRAMES_PER_CLASS);
        assertEquals(4L * 1024 * 1024, PriorityEgress.DEFAULT_BYTES_PER_CLASS);
    }

    @Test
    public void setValuesAreRead() throws Exception {
        final ChainSettings settings = parse("chain", "TRUE", "egresscapacity", "8",
                "egressbytes", "65536", "admissiontimeout", "2500");
        assertTrue(settings.enabled());
        assertEquals(8, settings.framesPerClass());
        assertEquals(65536, settings.bytesPerClass());
        assertEquals(2500, settings.admissionTimeoutMillis());
        assertEquals("zero disables", -1, parse("admissiontimeout", "0").admissionTimeoutMillis());
        assertFalse("other prefixes are ignored", ChainSettings.parse(
                java.util.Collections.singletonMap("chain", "true"), PREFIX).enabled());
    }

    @Test
    public void invalidValuesNameTheProperty() {
        final String[][] invalid = {{"egresscapacity", "0"}, {"egresscapacity", "many"},
            {"egresscapacity", "3000000000"}, {"egressbytes", "-1"}, {"egressbytes", "4MiB"},
            {"admissiontimeout", "soon"}};
        for (final String[] pair : invalid) {
            try {
                parse(pair[0], pair[1]);
                fail(pair[0] + "=" + pair[1] + " must be rejected");
            } catch (MALException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains(PREFIX + pair[0]));
            }
        }
    }
}

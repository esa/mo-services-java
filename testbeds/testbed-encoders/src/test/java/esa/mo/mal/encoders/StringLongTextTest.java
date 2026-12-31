/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Encoder - XML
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
package esa.mo.mal.encoders;

import esa.mo.mal.encoder.string.StringStreamFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.encoding.MALElementInputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementOutputStream;
import org.ccsds.moims.mo.mal.structures.Identifier;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/**
 * Tests that long texts arrive unchanged in the String encoding. The decoder
 * reads a message in blocks, and the bytes of a character can be in two of them.
 */
public class StringLongTextTest {

    private static final int BLOCK = 65536;

    @Test
    public void aCharacterAtTheEndOfABlockArrives() throws MALException {
        // Two, three and four bytes long
        for (final String character : new String[]{"\u00E9", "\u4E2D", "\uD83D\uDE80"}) {
            final int bytes = character.getBytes(StandardCharsets.UTF_8).length;
            for (int before = BLOCK - bytes - 1; before <= BLOCK + 1; before++) {
                assertArrives("a".repeat(before) + character + "b");
            }
            assertArrives(character.repeat(100000));
            assertArrives("a" + character.repeat(100000));
        }
        assertArrives("a".repeat(300000));
        assertArrives("");
    }

    /**
     * Writes a text with another one after it, and reads both again.
     */
    private static void assertArrives(final String text) throws MALException {
        final StringStreamFactory factory = new StringStreamFactory();
        final ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        final MALElementOutputStream output = factory.createOutputStream(encoded);
        output.writeElement(new Identifier(text), null);
        output.writeElement(new Identifier("next"), null);
        output.close();

        final MALElementInputStream input = factory.createInputStream(
                new ByteArrayInputStream(encoded.toByteArray()));
        final String received = ((Identifier) input.readElement(new Identifier(), null)).getValue();
        assertEquals("The number of characters", text.length(), received.length());
        assertTrue("The text was changed", text.equals(received));
        assertEquals(new Identifier("next"), input.readElement(new Identifier(), null));
    }
}

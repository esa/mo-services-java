/* ----------------------------------------------------------------------------
 * Copyright (C) 2027      European Space Agency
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
package esa.mo.mal.encoder.xml;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.encoding.MALElementInputStream;
import org.ccsds.moims.mo.mal.structures.Identifier;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.Test;

/**
 * Tests what happens to an input that is no XML: whoever reads the first
 * element gets the reason. The encoding itself logs nothing, because it does
 * not know who sent the message.
 */
public class XMLUnreadableInputTest {

    @Test
    public void theReasonComesWithTheFirstElement() throws MALException {
        // What follows is the text of the parser, in the language of the user
        assertRefused("no XML", "The input is not XML: .+");
        assertRefused("<?xml version=\"1.0\"?><Body", "The input is not XML: .+");
        assertRefused("", "The input is empty");
    }

    @Test
    public void theEncodingLogsNothing() throws MALException {
        final ByteArrayOutputStream log = new ByteArrayOutputStream();
        final PrintStream output = new PrintStream(log, true);
        final Handler handler = new Handler() {
            @Override
            public void publish(final LogRecord record) {
                if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                    output.println(new SimpleFormatter().format(record));
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        final PrintStream systemError = System.err;
        Logger.getLogger("").addHandler(handler);
        System.setErr(output);
        try {
            theReasonComesWithTheFirstElement();
        } finally {
            System.setErr(systemError);
            Logger.getLogger("").removeHandler(handler);
        }
        assertEquals("What was logged", "", log.toString());
    }

    private static void assertRefused(final String text, final String reason) throws MALException {
        final MALElementInputStream input = new XMLStreamFactory().createInputStream(
                new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
        try {
            fail("'" + text + "' was read as " + input.readElement(new Identifier(), null));
        } catch (MALException ex) {
            final String message = ex.getMessage().replaceAll("\\s+", " ");
            assertTrue("The reason: " + message, message.matches(reason) && !message.endsWith("null"));
        }
    }
}

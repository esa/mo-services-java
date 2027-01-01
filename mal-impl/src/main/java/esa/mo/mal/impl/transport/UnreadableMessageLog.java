/* ----------------------------------------------------------------------------
 * Copyright (C) 2027      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Generic Transport Framework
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

import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.NotFoundException;

/**
 * Logs the received messages that cannot be read: one line for each, because a
 * peer can send any number of them. The stack trace is logged at the level
 * {@code FINE}.
 */
public final class UnreadableMessageLog {

    private static final Logger LOGGER = Logger.getLogger(UnreadableMessageLog.class.getName());
    /**
     * How much of a text is logged, in characters: the sender may choose it.
     */
    private static final int MAXIMUM_TEXT_LENGTH = 200;

    private UnreadableMessageLog() {
    }

    /**
     * Logs a message that cannot be read.
     *
     * @param from The address of the sender, or null if it is not known.
     * @param part The part of the message that cannot be read.
     * @param reason Why it cannot be read.
     */
    public static void log(final Object from, final String part, final Exception reason) {
        final boolean explained = reason instanceof MALException || reason instanceof NotFoundException;
        LOGGER.log(Level.WARNING, "A message"
                + ((from == null) ? "" : " from " + oneLine(from.toString()))
                + " could not be read: " + part + ": "
                + oneLine(String.valueOf(explained ? reason.getMessage() : reason)));
        LOGGER.log(Level.FINE, "Why the message could not be read", reason);
    }

    private static String oneLine(final String text) {
        final boolean isLong = text.length() > MAXIMUM_TEXT_LENGTH;
        final String start = isLong ? text.substring(0, MAXIMUM_TEXT_LENGTH) + "..." : text;
        return start.replaceAll("[\\p{C}\\p{Zl}\\p{Zp}]+", " ");
    }
}

/* ----------------------------------------------------------------------------
 * Copyright (C) 2027      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Transport Testbed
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
package esa.mo.testbed.transport;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import org.junit.rules.ExternalResource;

/**
 * Records the warnings and errors that are logged during a test, and counts
 * their lines.
 */
public final class LogRecorder extends ExternalResource {

    private final List<LogRecord> records = new CopyOnWriteArrayList<LogRecord>();
    private final Handler handler = new Handler() {
        @Override
        public void publish(final LogRecord record) {
            if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                records.add(record);
            }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    @Override
    protected void before() {
        Logger.getLogger("").addHandler(handler);
    }

    @Override
    protected void after() {
        Logger.getLogger("").removeHandler(handler);
    }

    /**
     * Something that makes a transport log.
     */
    @FunctionalInterface
    public interface Action {

        /**
         * @throws Exception If it fails.
         */
        void run() throws Exception;
    }

    /**
     * Counts the lines that are logged after an action, with those of the stack
     * traces.
     *
     * @param action The action.
     * @param texts What a single line has to say.
     * @return The number of lines, or what is missing in the single line.
     * @throws Exception If the action fails.
     */
    public Object linesAfter(final Action action, final String... texts) throws Exception {
        records.clear();
        action.run();

        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (records.isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        Thread.sleep(200); // What else is logged for the same reason

        int lines = 0;
        for (final LogRecord record : records) {
            final StringWriter text = new StringWriter();
            text.write(messageOf(record));
            if (record.getThrown() != null) {
                text.write("\n");
                record.getThrown().printStackTrace(new PrintWriter(text));
            }
            lines += text.toString().split("\\R").length;
        }
        if (lines == 1) {
            for (final String text : texts) {
                if (!lastMessage().contains(text)) {
                    return "no " + text + " in: " + lastMessage();
                }
            }
        }
        return lines;
    }

    /**
     * @return The message that was logged last, without its stack trace.
     */
    public String lastMessage() {
        return messageOf(records.get(records.size() - 1));
    }

    private static String messageOf(final LogRecord record) {
        return new SimpleFormatter().formatMessage(record);
    }
}

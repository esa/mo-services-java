/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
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
package esa.mo.testbed.transport.perf;

import java.util.concurrent.ConcurrentHashMap;

/**
 * The times at which messages in flight passed each step, for the per-step
 * breakdown. Only messages (not replies) are tracked; an entry lives from the
 * send call until delivery.
 *
 * <p>
 * All times come from one clock ({@link System#nanoTime()}) because every node
 * runs in the same JVM. The entry map provides the ordering between the
 * sending thread, the egress writer and the receiving thread: a time written
 * before an entry is published, or a field written before the frame is handed
 * to the link, is visible to the thread that receives the frame.
 */
final class StepTimes {

    /**
     * One message's step times; 0 means not reached (yet).
     */
    static final class Entry {

        final long callStart;
        volatile long admitted;
        volatile long writeStart;
        volatile long writeEnd;
        volatile long arrived;

        Entry(final long callStart) {
            this.callStart = callStart;
        }
    }

    private final ConcurrentHashMap<Long, Entry> entries = new ConcurrentHashMap<Long, Entry>();

    Entry start(final long key, final long callStart) {
        final Entry entry = new Entry(callStart);
        entries.put(key, entry);
        return entry;
    }

    Entry get(final long key) {
        return entries.get(key);
    }

    Entry remove(final long key) {
        return entries.remove(key);
    }

    /**
     * @return The entries of messages that never arrived (lost, or still in
     * flight).
     */
    int pending() {
        return entries.size();
    }

    void clear() {
        entries.clear();
    }
}

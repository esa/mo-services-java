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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jdk.jfr.Configuration;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordingFile;

/**
 * Records a measurement window with Java Flight Recorder and summarises the
 * recording: where CPU time goes, which locks are contended, where threads
 * park, and what is allocated. The recording file is kept for detailed analysis
 * (for example in JDK Mission Control).
 *
 * <p>
 * Each finding is attributed to the first stack frame in the project's
 * packages, so it points at code that can be changed. The packages default to
 * the MO ones and are set with {@value #PACKAGES_PROPERTY} (comma-separated
 * prefixes), so a transport in another package is covered too. The harness's
 * own package is never attributed.
 *
 * <p>
 * Lock and park events shorter than {@value #THRESHOLD_PROPERTY} microseconds
 * (default 100) are not recorded: shorter thresholds see more but cost more,
 * and recording itself costs a few percent.
 */
final class JfrProfiler {

    static final String PACKAGES_PROPERTY = "testbed.transport.profile.packages";
    static final String THRESHOLD_PROPERTY = "testbed.transport.profile.lockThresholdMicros";

    private static final String HARNESS_PACKAGE = "esa.mo.testbed.";
    private static final int TOP = 10;

    private final List<String> packages;
    private Recording recording;

    JfrProfiler() {
        final String configured = System.getProperty(PACKAGES_PROPERTY, "esa.mo.,org.ccsds.moims.");
        final List<String> list = new ArrayList<String>();
        for (final String prefix : configured.split(",")) {
            if (!prefix.trim().isEmpty()) {
                list.add(prefix.trim());
            }
        }
        this.packages = Collections.unmodifiableList(list);
    }

    void start() throws IOException {
        try {
            recording = new Recording(Configuration.getConfiguration("profile"));
        } catch (java.text.ParseException ex) {
            throw new IOException("JFR profile settings unreadable", ex);
        }
        final Duration threshold = Duration.ofNanos(
                1000L * Long.getLong(THRESHOLD_PROPERTY, 100L));
        // CPU sampling every 10 ms whatever the JDK's "profile" settings say,
        // so that a short scenario still gets samples.
        recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(10));
        recording.enable("jdk.JavaMonitorEnter").withThreshold(threshold).withStackTrace();
        recording.enable("jdk.ThreadPark").withThreshold(threshold).withStackTrace();
        recording.setToDisk(true);
        recording.start();
    }

    /**
     * Stops recording, writes the recording file, and summarises it.
     *
     * @param file Where to write the recording.
     * @return The summary, for reports.
     */
    Map<String, Object> stop(final Path file) throws IOException {
        recording.stop();
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            recording.dump(file);
        } finally {
            recording.close();
        }
        final Map<String, Object> summary = summarize(file);
        summary.put("recording", file.getFileName().toString());
        return summary;
    }

    Map<String, Object> summarize(final Path file) throws IOException {
        final Tally cpu = new Tally();
        final Tally cpuProject = new Tally();
        final Tally monitors = new Tally();
        final Tally parks = new Tally();
        final Tally allocations = new Tally();
        try (RecordingFile events = new RecordingFile(file)) {
            while (events.hasMoreEvents()) {
                final RecordedEvent event = events.readEvent();
                switch (event.getEventType().getName()) {
                    case "jdk.ExecutionSample":
                        cpu.add(topFrame(event.getStackTrace()), 1);
                        cpuProject.add(projectFrame(event.getStackTrace()), 1);
                        break;
                    case "jdk.JavaMonitorEnter":
                        monitors.add(className(event, "monitorClass") + " at "
                                + projectFrame(event.getStackTrace()), event.getDuration().toNanos());
                        break;
                    case "jdk.ThreadPark":
                        parks.add(className(event, "parkedClass") + " at "
                                + projectFrame(event.getStackTrace()), event.getDuration().toNanos());
                        break;
                    case "jdk.ObjectAllocationSample":
                        allocations.add(className(event, "objectClass") + " at "
                                + projectFrame(event.getStackTrace()), event.getLong("weight"));
                        break;
                    case "jdk.ObjectAllocationInNewTLAB":
                        allocations.add(className(event, "objectClass") + " at "
                                + projectFrame(event.getStackTrace()), event.getLong("tlabSize"));
                        break;
                    default:
                        break;
                }
            }
        }
        final Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("cpuSamples", cpu.total());
        map.put("hotMethods", cpu.top("samples", false));
        map.put("hotProjectCode", cpuProject.top("samples", false));
        map.put("contendedLocks", monitors.top("blockedMillis", true));
        map.put("threadParks", parks.top("parkedMillis", true));
        map.put("allocations", allocations.top("sampledMB", false));
        return map;
    }

    private static String topFrame(final RecordedStackTrace trace) {
        if (trace == null || trace.getFrames().isEmpty()) {
            return "(no stack)";
        }
        return method(trace.getFrames().get(0));
    }

    private String projectFrame(final RecordedStackTrace trace) {
        if (trace == null) {
            return "(no stack)";
        }
        for (final RecordedFrame frame : trace.getFrames()) {
            final String type = frame.getMethod().getType().getName();
            if (type.startsWith(HARNESS_PACKAGE)) {
                return "(harness)";
            }
            for (final String prefix : packages) {
                if (type.startsWith(prefix)) {
                    return method(frame);
                }
            }
        }
        return "(outside project code)";
    }

    private static String method(final RecordedFrame frame) {
        final String type = frame.getMethod().getType().getName();
        final String simple = type.substring(type.lastIndexOf('.') + 1);
        return simple + "." + frame.getMethod().getName() + ":" + frame.getLineNumber();
    }

    private static String className(final RecordedEvent event, final String field) {
        if (!event.hasField(field)) {
            return "?";
        }
        final RecordedClass type = event.getClass(field);
        return (type != null) ? type.getName() : "?";
    }

    /**
     * Totals by key, reported as the top entries.
     */
    private static final class Tally {

        private final Map<String, long[]> byKey = new HashMap<String, long[]>();
        private long total;

        void add(final String key, final long amount) {
            final long[] entry = byKey.computeIfAbsent(key, k -> new long[2]);
            entry[0] += amount;
            entry[1]++;
            total += amount;
        }

        long total() {
            return total;
        }

        List<Map<String, Object>> top(final String unit, final boolean nanos) {
            final List<Map.Entry<String, long[]>> entries
                    = new ArrayList<Map.Entry<String, long[]>>(byKey.entrySet());
            entries.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
            final List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
            for (final Map.Entry<String, long[]> entry : entries.subList(0, Math.min(TOP, entries.size()))) {
                final Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("where", entry.getKey());
                final long amount = entry.getValue()[0];
                if (nanos) {
                    row.put(unit, FlowRecorder.round(amount / 1e6));
                    row.put("events", entry.getValue()[1]);
                } else if (unit.endsWith("MB")) {
                    row.put(unit, FlowRecorder.round(amount / 1e6));
                } else {
                    row.put(unit, amount);
                }
                row.put("sharePercent", FlowRecorder.round(total > 0 ? 100.0 * amount / total : 0));
                list.add(row);
            }
            return list;
        }
    }
}

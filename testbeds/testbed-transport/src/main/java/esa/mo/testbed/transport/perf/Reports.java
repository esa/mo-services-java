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
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds, writes and reads reports. A report is a map: what was measured, on
 * what, and the results of each scenario and sweep. It is written as JSON (for
 * comparison and history) and as Markdown (for reading).
 */
public final class Reports {

    /**
     * Report format version, increased when the layout changes incompatibly.
     */
    public static final int FORMAT_VERSION = 1;

    /**
     * A free-text label stored in the report, e.g. a branch or binding version.
     */
    public static final String LABEL_PROPERTY = "testbed.transport.label";

    private static final DateTimeFormatter STAMP
            = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private Reports() {
    }

    /**
     * @param suite The suite's name.
     * @param transport The measured transport's name.
     * @return An empty report with its description and environment.
     */
    public static Map<String, Object> create(final String suite, final String transport) {
        final Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("report", "transport-performance");
        report.put("formatVersion", FORMAT_VERSION);
        report.put("suite", suite);
        report.put("transport", transport);
        final String label = System.getProperty(LABEL_PROPERTY);
        if (label != null && !label.trim().isEmpty()) {
            report.put("label", label.trim());
        }
        report.put("createdAt", Instant.now().toString());
        report.put("environment", environment());
        report.put("scenarios", new ArrayList<Object>());
        report.put("sweeps", new ArrayList<Object>());
        return report;
    }

    @SuppressWarnings("unchecked")
    public static void addScenario(final Map<String, Object> report, final Map<String, Object> result) {
        ((List<Object>) report.get("scenarios")).add(result);
    }

    @SuppressWarnings("unchecked")
    public static void addSweep(final Map<String, Object> report, final Map<String, Object> result) {
        ((List<Object>) report.get("sweeps")).add(result);
    }

    private static Map<String, Object> environment() {
        final Map<String, Object> env = new LinkedHashMap<String, Object>();
        env.put("javaVersion", System.getProperty("java.version"));
        env.put("javaVendor", System.getProperty("java.vendor"));
        env.put("vm", System.getProperty("java.vm.name"));
        env.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version"));
        env.put("arch", System.getProperty("os.arch"));
        env.put("cpus", Runtime.getRuntime().availableProcessors());
        env.put("maxHeapMB", Runtime.getRuntime().maxMemory() / (1024 * 1024));
        final List<String> collectors = new ArrayList<String>();
        for (final GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            collectors.add(gc.getName());
        }
        env.put("garbageCollectors", collectors);
        return env;
    }

    /**
     * Writes a report as JSON and Markdown.
     *
     * @param report The report.
     * @param directory The output directory, created if needed.
     * @return The JSON file; the Markdown file has the same name ending in
     * {@code .md}.
     */
    public static Path write(final Map<String, Object> report, final Path directory) throws IOException {
        Files.createDirectories(directory);
        final String base = fileName(report.get("suite") + "-" + report.get("transport") + "-"
                + STAMP.format(Instant.parse((String) report.get("createdAt"))));
        final Path json = directory.resolve(base + ".json");
        Files.write(json, Json.write(report).getBytes(StandardCharsets.UTF_8));
        Files.write(directory.resolve(base + ".md"),
                MarkdownReport.render(report).getBytes(StandardCharsets.UTF_8));
        return json;
    }

    /**
     * @param file A report written by {@link #write}.
     * @return The report.
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> read(final Path file) throws IOException {
        final Object value = Json.read(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
        if (!(value instanceof Map) || !"transport-performance".equals(((Map<?, ?>) value).get("report"))) {
            throw new IOException(file + " is not a transport performance report");
        }
        return (Map<String, Object>) value;
    }

    /**
     * @return The text with every character that is unsafe in a file name
     * replaced.
     */
    static String fileName(final String text) {
        return text.replaceAll("[^A-Za-z0-9._+-]", "_");
    }
}

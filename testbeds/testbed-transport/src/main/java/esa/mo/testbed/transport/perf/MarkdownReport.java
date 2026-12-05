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

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Renders a report as Markdown for reading. Works on the report's map form, so
 * a report read back from JSON renders the same as a fresh one.
 */
public final class MarkdownReport {

    private static final int PROFILE_ROWS = 5;

    private MarkdownReport() {
    }

    /**
     * @param report A report.
     * @return The report as Markdown.
     */
    public static String render(final Map<String, Object> report) {
        final StringBuilder md = new StringBuilder();
        md.append("# Transport performance: ").append(report.get("transport"))
                .append(" (").append(report.get("suite")).append(" suite)\n\n");
        if (report.get("label") != null) {
            md.append("Label: **").append(report.get("label")).append("**  \n");
        }
        md.append("Created: ").append(report.get("createdAt")).append("  \n");
        md.append("Environment: ").append(environment(report)).append("\n\n");
        md.append("All nodes run in one JVM, so one clock times every step, and the cost figures ")
                .append("cover both ends of each link and the harness itself. Latencies are measured from ")
                .append("each message's intended send time.\n\n");

        final List<Object> scenarios = Results.list(report, "scenarios");
        if (!scenarios.isEmpty()) {
            md.append("## Overview\n\n");
            md.append("| Scenario | Flow | Delivered/s | MB/s | Lag p50 | Lag p99 | Round trip p50 | ")
                    .append("Round trip p99 | Lost or failed |\n");
            md.append("|---|---|---:|---:|---:|---:|---:|---:|---:|\n");
            for (final Object scenario : scenarios) {
                for (final Object flow : Results.list(scenario, "flows")) {
                    md.append("| ").append(Results.get(scenario, "name"))
                            .append(" | ").append(Results.get(flow, "name"))
                            .append(" | ").append(count(Results.number(flow, "deliveredPerSecond")))
                            .append(" | ").append(decimal(Results.number(flow, "payloadMBPerSecond")))
                            .append(" | ").append(time(flow, "latency.lag.p50Micros"))
                            .append(" | ").append(time(flow, "latency.lag.p99Micros"))
                            .append(" | ").append(time(flow, "latency.roundTrip.p50Micros"))
                            .append(" | ").append(time(flow, "latency.roundTrip.p99Micros"))
                            .append(" | ").append(problems(flow))
                            .append(" |\n");
                }
            }
            md.append('\n');
            for (final Object scenario : scenarios) {
                scenario(md, scenario);
            }
        }

        final List<Object> sweeps = Results.list(report, "sweeps");
        if (!sweeps.isEmpty()) {
            md.append("## Scaling\n\n");
            md.append("Efficiency is the throughput gained relative to the parameter's growth (1.0 = ")
                    .append("linear). The knee is where it first drops below ")
                    .append(Sweep.KNEE_EFFICIENCY).append(": adding more stops paying, which ")
                    .append("usually points at contention or a saturated resource.\n\n");
            for (final Object sweep : sweeps) {
                sweep(md, sweep);
            }
        }
        glossary(md);
        return md.toString();
    }

    private static void scenario(final StringBuilder md, final Object scenario) {
        md.append("## ").append(Results.get(scenario, "name")).append("\n\n");
        final Object description = Results.get(scenario, "description");
        if (description != null && !description.toString().isEmpty()) {
            md.append(description).append("\n\n");
        }
        md.append("- Transport: ").append(Results.get(scenario, "transport"))
                .append(", capabilities ").append(Results.get(scenario, "capabilities")).append('\n');
        md.append("- Link conditions: ").append(conditions(Results.get(scenario, "conditions"))).append('\n');
        md.append("- Parameters: ").append(inline(Results.get(scenario, "parameters"))).append("\n");
        if (Boolean.FALSE.equals(Results.get(scenario, "drained"))) {
            md.append("- **Not everything arrived** before the drain period ended (see Lost or failed).\n");
        }
        final double lost = Results.number(scenario, "linksLost");
        if (lost > 0) {
            md.append("- **").append((long) lost).append(" link(s) closed** during the run.\n");
        }
        md.append('\n');

        md.append("| Flow | Pattern | Priority | Size | Rate | Sent | Delivered/s | Lag p50 | Lag p99 | ")
                .append("Lag max | First reply p50 | Round trip p50 | Round trip p99 | Lost or failed |\n");
        md.append("|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        for (final Object flow : Results.list(scenario, "flows")) {
            md.append("| ").append(Results.get(flow, "name"))
                    .append(" | ").append(Results.get(flow, "pattern"))
                    .append(" | ").append(Results.get(flow, "priority"))
                    .append(" | ").append(bytes(Results.number(flow, "sizeBytes")))
                    .append(" | ").append(Results.get(flow, "ratePerSecond"))
                    .append(" | ").append(count(Results.number(flow, "sent")))
                    .append(" | ").append(count(Results.number(flow, "deliveredPerSecond")))
                    .append(" | ").append(time(flow, "latency.lag.p50Micros"))
                    .append(" | ").append(time(flow, "latency.lag.p99Micros"))
                    .append(" | ").append(time(flow, "latency.lag.maxMicros"))
                    .append(" | ").append(time(flow, "latency.firstReply.p50Micros"))
                    .append(" | ").append(time(flow, "latency.roundTrip.p50Micros"))
                    .append(" | ").append(time(flow, "latency.roundTrip.p99Micros"))
                    .append(" | ").append(problems(flow))
                    .append(" |\n");
        }
        md.append('\n');

        md.append("Where the time goes (median / 99th percentile):\n\n");
        md.append("| Flow | Behind schedule | Admission | Queue | Wire | Receive | Send call |\n");
        md.append("|---|---:|---:|---:|---:|---:|---:|\n");
        for (final Object flow : Results.list(scenario, "flows")) {
            md.append("| ").append(Results.get(flow, "name"));
            for (final String step : new String[]{"behind", "admission", "queue", "wire", "receive",
                "sendCall"}) {
                md.append(" | ").append(time(flow, "steps." + step + ".p50Micros"))
                        .append(" / ").append(time(flow, "steps." + step + ".p99Micros"));
            }
            md.append(" |\n");
        }
        for (final Object flow : Results.list(scenario, "flows")) {
            if (Results.get(flow, "latency.publishSpread") != null) {
                md.append("\nPublish spread of ").append(Results.get(flow, "name"))
                        .append(" (first to last subscriber): median ")
                        .append(time(flow, "latency.publishSpread.p50Micros"))
                        .append(", 99th percentile ").append(time(flow, "latency.publishSpread.p99Micros"))
                        .append('\n');
            }
        }
        md.append('\n');

        final Object cost = Results.get(scenario, "cost");
        md.append("Cost: ").append(decimal(Results.number(cost, "cpuMicrosPerMessage")))
                .append(" µs CPU and ").append(count(Results.number(cost, "allocatedBytesPerMessage")))
                .append(" bytes allocated per delivered frame; ")
                .append(decimal(Results.number(cost, "cpuCoresBusy"))).append(" of ")
                .append(count(Results.number(cost, "cpus"))).append(" cores busy; ")
                .append(count(Results.number(cost, "gcCount"))).append(" GCs (")
                .append(count(Results.number(cost, "gcMillis"))).append(" ms); threads ")
                .append(count(Results.number(cost, "threadsBefore"))).append(" → peak ")
                .append(count(Results.number(cost, "threadsPeak"))).append("; heap peak ")
                .append(decimal(Results.number(cost, "heapUsedPeakMB"))).append(" MB");
        if (!Double.isNaN(Results.number(cost, "retainedHeapGrowthMB"))) {
            md.append("; heap retained under load +")
                    .append(decimal(Results.number(cost, "retainedHeapGrowthMB"))).append(" MB");
        }
        md.append(".\n\n");

        final Object wire = Results.get(scenario, "wire");
        md.append("Wire: ").append(count(Results.number(wire, "framesPerSecond"))).append(" frames/s, ")
                .append(decimal(Results.number(wire, "frameMBPerSecond"))).append(" MB/s; framing adds ")
                .append(decimal(Results.number(wire, "framingBytesPerFrame"))).append(" bytes per frame (")
                .append(decimal(Results.number(wire, "payloadSharePercent")))
                .append("% of the bytes are payload).\n\n");

        final Object metrics = Results.get(scenario, "transportMetrics");
        if (metrics instanceof Map && !((Map<?, ?>) metrics).isEmpty()) {
            md.append("Transport metrics: ").append(inline(metrics)).append("\n\n");
        }

        final Object profile = Results.get(scenario, "profile");
        if (profile != null) {
            md.append("Profile (recording `").append(Results.get(profile, "recording")).append("`, ")
                    .append(count(Results.number(profile, "cpuSamples"))).append(" CPU samples):\n\n");
            table(md, "Hot project code", profile, "hotProjectCode", "samples");
            table(md, "Hottest methods", profile, "hotMethods", "samples");
            table(md, "Contended locks", profile, "contendedLocks", "blockedMillis");
            table(md, "Thread parks", profile, "threadParks", "parkedMillis");
            table(md, "Allocations", profile, "allocations", "sampledMB");
        }
    }

    private static void table(final StringBuilder md, final String title, final Object profile,
            final String key, final String unit) {
        final List<Object> rows = Results.list(profile, key);
        if (rows.isEmpty()) {
            return;
        }
        md.append("| ").append(title).append(" | ").append(unit).append(" | Share |\n");
        md.append("|---|---:|---:|\n");
        for (final Object row : rows.subList(0, Math.min(PROFILE_ROWS, rows.size()))) {
            md.append("| `").append(Results.get(row, "where")).append("` | ")
                    .append(decimal(Results.number(row, unit))).append(" | ")
                    .append(decimal(Results.number(row, "sharePercent"))).append("% |\n");
        }
        md.append('\n');
    }

    private static void sweep(final StringBuilder md, final Object sweep) {
        md.append("### ").append(Results.get(sweep, "name")).append("\n\n");
        if (Results.get(sweep, "description") != null) {
            md.append(Results.get(sweep, "description")).append("\n\n");
        }
        final String parameter = String.valueOf(Results.get(sweep, "parameter"));
        md.append("| ").append(parameter).append(" | Throughput/s | p50 | p99 | Efficiency | ")
                .append("CPU µs/frame | Cores busy |\n");
        md.append("|---:|---:|---:|---:|---:|---:|---:|\n");
        for (final Object point : Results.list(sweep, "points")) {
            md.append("| ").append(count(Results.number(point, parameter)))
                    .append(" | ").append(count(Results.number(point, "throughputPerSecond")))
                    .append(" | ").append(time(point, "p50Micros"))
                    .append(" | ").append(time(point, "p99Micros"))
                    .append(" | ").append(decimal(Results.number(point, "efficiency")))
                    .append(" | ").append(decimal(Results.number(point, "cpuMicrosPerMessage")))
                    .append(" | ").append(decimal(Results.number(point, "cpuCoresBusy")))
                    .append(" |\n");
        }
        final Object knee = Results.get(sweep, "knee");
        md.append("\nPeak at ").append(parameter).append(" = ").append(Results.get(sweep, "peakAt"))
                .append(". ").append(knee == null ? "No knee: scaling stayed efficient over the range."
                        : "Knee at " + parameter + " = " + knee + ".").append("\n\n");
    }

    private static void glossary(final StringBuilder md) {
        md.append("## Reading the numbers\n\n");
        md.append("- **Lag**: intended send time to delivery at the receiving node (one way).\n");
        md.append("- **First reply / round trip**: intended send time to the first / last reply ")
                .append("arriving back.\n");
        md.append("- **Behind schedule**: intended send time to the send call: a fixed-rate sender ")
                .append("that cannot keep up (its earlier sends blocked) falls behind, and that time ")
                .append("counts as latency. Near zero for a sender that keeps up.\n");
        md.append("- **Admission**: waiting for room in the link's bounded outgoing queue ")
                .append("(back-pressure).\n");
        md.append("- **Queue**: admitted to the start of its write: waiting behind other frames, ")
                .append("which is where priority acts.\n");
        md.append("- **Wire**: start of the write to arrival at the receiving node: the transport ")
                .append("and the link.\n");
        md.append("- **Receive**: arrival to delivery: the receiving chain.\n");
        md.append("- **Send call**: how long the link's send call blocks the writer.\n");
        md.append("- **Lost or failed**: messages or replies that never arrived, plus sends and ")
                .append("writes that failed.\n");
    }

    private static String environment(final Map<String, Object> report) {
        final Object env = report.get("environment");
        return "Java " + Results.get(env, "javaVersion") + " (" + Results.get(env, "vm") + "), "
                + Results.get(env, "os") + " " + Results.get(env, "arch") + ", "
                + count(Results.number(env, "cpus")) + " CPUs, max heap "
                + count(Results.number(env, "maxHeapMB")) + " MB";
    }

    private static String conditions(final Object conditions) {
        if (!(conditions instanceof Map)) {
            return "none";
        }
        final StringBuilder text = new StringBuilder();
        final double bandwidth = Results.number(conditions, "bandwidthBitsPerSecond");
        if (bandwidth > 0) {
            text.append(decimal(bandwidth / 1e6)).append(" Mbit/s, ");
        }
        final double delay = Results.number(conditions, "delayMillis");
        if (delay > 0) {
            text.append("delay ").append(decimal(delay)).append(" ms, ");
        }
        final double jitter = Results.number(conditions, "jitterMillis");
        if (jitter > 0) {
            text.append("jitter up to ").append(decimal(jitter)).append(" ms, ");
        }
        for (final String key : new String[]{"lossRate", "duplicateRate", "reorderRate"}) {
            final double rate = Results.number(conditions, key);
            if (rate > 0) {
                text.append(key.replace("Rate", "")).append(' ').append(decimal(rate * 100)).append("%, ");
            }
        }
        return text.length() == 0 ? "none" : text.substring(0, text.length() - 2);
    }

    private static String inline(final Object map) {
        if (!(map instanceof Map)) {
            return String.valueOf(map);
        }
        final StringBuilder text = new StringBuilder();
        for (final Map.Entry<?, ?> entry : ((Map<?, ?>) map).entrySet()) {
            if (text.length() > 0) {
                text.append(", ");
            }
            text.append(entry.getKey()).append(' ').append(entry.getValue());
        }
        return text.toString();
    }

    private static String problems(final Object flow) {
        double total = 0;
        for (final String key : new String[]{"undelivered", "repliesUndelivered", "sendFailures",
            "writeFailures", "replyFailures"}) {
            final double value = Results.number(flow, key);
            if (!Double.isNaN(value) && value > 0) {
                total += value;
            }
        }
        return count(total);
    }

    /**
     * @return A duration in microseconds, in a readable unit; "–" if missing.
     */
    static String time(final Object root, final String path) {
        return time(Results.number(root, path));
    }

    static String time(final double micros) {
        if (Double.isNaN(micros)) {
            return "–";
        }
        if (micros < 1000) {
            return String.format(Locale.ROOT, "%.0f µs", micros);
        }
        if (micros < 1_000_000) {
            return String.format(Locale.ROOT, "%.1f ms", micros / 1000);
        }
        return String.format(Locale.ROOT, "%.2f s", micros / 1_000_000);
    }

    static String count(final double value) {
        if (Double.isNaN(value)) {
            return "–";
        }
        return String.format(Locale.ROOT, "%,.0f", value);
    }

    static String decimal(final double value) {
        if (Double.isNaN(value)) {
            return "–";
        }
        return (Math.abs(value) >= 100) ? String.format(Locale.ROOT, "%,.0f", value) : String.format(Locale.ROOT, "%.2f", value);
    }

    static String bytes(final double value) {
        if (Double.isNaN(value)) {
            return "–";
        }
        if (value >= 1 << 20) {
            return String.format(Locale.ROOT, "%.1f MiB", value / (1 << 20));
        }
        if (value >= 1024) {
            return String.format(Locale.ROOT, "%.1f KiB", value / 1024);
        }
        return String.format(Locale.ROOT, "%.0f B", value);
    }
}

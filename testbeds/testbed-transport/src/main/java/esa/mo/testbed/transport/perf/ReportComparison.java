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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Compares two reports side by side: scenarios and flows are matched by name,
 * and each measurement's change is marked better or worse when it moves by more
 * than a threshold (default {@value #DEFAULT_THRESHOLD_PERCENT}%). Typical uses:
 * a transport before and after an optimisation, two versions of a binding, or
 * two transports run through the same suite.
 *
 * <p>
 * Only measurements taken on comparable environments compare well; the
 * comparison states any difference in Java version, CPUs or heap.
 */
public final class ReportComparison {

    public static final double DEFAULT_THRESHOLD_PERCENT = 10;

    private static final String[][] FLOW_METRICS = {
        {"deliveredPerSecond", "Delivered/s", "higher", "count"},
        {"exchangesPerSecond", "Exchanges/s", "higher", "count"},
        {"latency.lag.p50Micros", "Lag p50", "lower", "time"},
        {"latency.lag.p99Micros", "Lag p99", "lower", "time"},
        {"latency.firstReply.p50Micros", "First reply p50", "lower", "time"},
        {"latency.roundTrip.p50Micros", "Round trip p50", "lower", "time"},
        {"latency.roundTrip.p99Micros", "Round trip p99", "lower", "time"},
        {"steps.queue.p99Micros", "Queue p99", "lower", "time"},
        {"steps.wire.p50Micros", "Wire p50", "lower", "time"},
    };

    private static final String[][] SCENARIO_METRICS = {
        {"cost.cpuMicrosPerMessage", "CPU µs per frame", "lower", "decimal"},
        {"cost.allocatedBytesPerMessage", "Bytes allocated per frame", "lower", "count"},
        {"cost.threadsPeak", "Threads (peak)", "lower", "count"},
        {"cost.retainedHeapGrowthMB", "Heap retained under load (MB)", "lower", "decimal"},
        {"wire.framingBytesPerFrame", "Framing bytes per frame", "lower", "decimal"},
    };

    private ReportComparison() {
    }

    /**
     * @param baseline The reference report.
     * @param candidate The report compared with it.
     * @param thresholdPercent The change below which a measurement counts as
     * unchanged.
     * @return The comparison as Markdown.
     */
    public static String render(final Map<String, Object> baseline, final Map<String, Object> candidate,
            final double thresholdPercent) {
        final StringBuilder md = new StringBuilder();
        md.append("# Transport performance comparison\n\n");
        md.append("| | Baseline | Candidate |\n|---|---|---|\n");
        row(md, "Transport", baseline.get("transport"), candidate.get("transport"));
        row(md, "Label", baseline.get("label"), candidate.get("label"));
        row(md, "Suite", baseline.get("suite"), candidate.get("suite"));
        row(md, "Created", baseline.get("createdAt"), candidate.get("createdAt"));
        for (final String key : new String[]{"javaVersion", "cpus", "maxHeapMB", "os"}) {
            row(md, key, Results.get(baseline, "environment." + key), Results.get(candidate, "environment." + key));
        }
        md.append('\n');
        final List<String> differences = new ArrayList<String>();
        for (final String key : new String[]{"javaVersion", "cpus", "maxHeapMB"}) {
            if (!Objects.equals(String.valueOf(Results.get(baseline, "environment." + key)),
                    String.valueOf(Results.get(candidate, "environment." + key)))) {
                differences.add(key);
            }
        }
        if (!differences.isEmpty()) {
            md.append("**The environments differ** (").append(String.join(", ", differences))
                    .append("): part of any change may come from the environment, not the code.\n\n");
        }
        md.append("Changes smaller than ").append(MarkdownReport.decimal(thresholdPercent))
                .append("% are shown as unchanged (~). Run-to-run noise on a shared machine is often ")
                .append("5–10%; repeat a run before acting on a small change.\n\n");

        final List<String> onlyBaseline = new ArrayList<String>();
        for (final Object scenario : Results.list(baseline, "scenarios")) {
            final String name = String.valueOf(Results.get(scenario, "name"));
            if (Results.scenario(candidate, name) == null) {
                onlyBaseline.add(name);
            }
        }
        final List<String> onlyCandidate = new ArrayList<String>();
        for (final Object scenario : Results.list(candidate, "scenarios")) {
            final String name = String.valueOf(Results.get(scenario, "name"));
            final Object before = Results.scenario(baseline, name);
            if (before == null) {
                onlyCandidate.add(name);
                continue;
            }
            scenario(md, name, before, scenario, thresholdPercent);
        }
        sweeps(md, baseline, candidate);
        if (!onlyBaseline.isEmpty()) {
            md.append("Only in the baseline: ").append(String.join(", ", onlyBaseline)).append(".\n\n");
        }
        if (!onlyCandidate.isEmpty()) {
            md.append("Only in the candidate: ").append(String.join(", ", onlyCandidate)).append(".\n\n");
        }
        return md.toString();
    }

    private static void scenario(final StringBuilder md, final String name, final Object before,
            final Object after, final double threshold) {
        md.append("## ").append(name).append("\n\n");
        md.append("| Flow | Measurement | Baseline | Candidate | Change |\n");
        md.append("|---|---|---:|---:|---|\n");
        for (final Object flow : Results.list(after, "flows")) {
            final String flowName = String.valueOf(Results.get(flow, "name"));
            final Object reference = Results.flow(before, flowName);
            if (reference == null) {
                md.append("| ").append(flowName).append(" | (new flow) | | | |\n");
                continue;
            }
            for (final String[] metric : FLOW_METRICS) {
                compare(md, flowName, metric, reference, flow, threshold);
            }
        }
        for (final String[] metric : SCENARIO_METRICS) {
            compare(md, "(all)", metric, before, after, threshold);
        }
        md.append('\n');
    }

    private static void compare(final StringBuilder md, final String flow, final String[] metric,
            final Object before, final Object after, final double threshold) {
        final double a = Results.number(before, metric[0]);
        final double b = Results.number(after, metric[0]);
        if (Double.isNaN(a) && Double.isNaN(b)) {
            return;
        }
        md.append("| ").append(flow).append(" | ").append(metric[1])
                .append(" | ").append(format(a, metric[3]))
                .append(" | ").append(format(b, metric[3]))
                .append(" | ").append(change(a, b, "higher".equals(metric[2]), threshold))
                .append(" |\n");
    }

    private static void sweeps(final StringBuilder md, final Map<String, Object> baseline,
            final Map<String, Object> candidate) {
        boolean header = false;
        for (final Object sweep : Results.list(candidate, "sweeps")) {
            final Object name = Results.get(sweep, "name");
            Object before = null;
            for (final Object candidateSweep : Results.list(baseline, "sweeps")) {
                if (Objects.equals(name, Results.get(candidateSweep, "name"))) {
                    before = candidateSweep;
                }
            }
            if (before == null) {
                continue;
            }
            if (!header) {
                md.append("## Scaling\n\n| Sweep | Baseline peak | Candidate peak | Baseline knee | ")
                        .append("Candidate knee |\n|---|---:|---:|---:|---:|\n");
                header = true;
            }
            md.append("| ").append(name)
                    .append(" | ").append(MarkdownReport.count(Results.number(before, "peakThroughputPerSecond")))
                    .append(" at ").append(Results.get(before, "peakAt"))
                    .append(" | ").append(MarkdownReport.count(Results.number(sweep, "peakThroughputPerSecond")))
                    .append(" at ").append(Results.get(sweep, "peakAt"))
                    .append(" | ").append(knee(Results.get(before, "knee")))
                    .append(" | ").append(knee(Results.get(sweep, "knee")))
                    .append(" |\n");
        }
        if (header) {
            md.append('\n');
        }
    }

    private static String knee(final Object knee) {
        return (knee == null) ? "none" : knee.toString();
    }

    private static String change(final double a, final double b, final boolean higherIsBetter,
            final double threshold) {
        if (Double.isNaN(a) || Double.isNaN(b)) {
            return "n/a";
        }
        if (a == 0) {
            return (b == 0) ? "~" : "n/a";
        }
        final double percent = 100.0 * (b - a) / Math.abs(a);
        final String text = String.format(Locale.ROOT, "%+.1f%%", percent);
        if (Math.abs(percent) < threshold) {
            return "~ " + text;
        }
        final boolean better = (percent > 0) == higherIsBetter;
        return (better ? "better " : "**worse** ") + text;
    }

    private static String format(final double value, final String kind) {
        switch (kind) {
            case "time":
                return MarkdownReport.time(value);
            case "count":
                return MarkdownReport.count(value);
            default:
                return MarkdownReport.decimal(value);
        }
    }

    private static void row(final StringBuilder md, final String name, final Object a, final Object b) {
        md.append("| ").append(name).append(" | ").append(a == null ? "–" : a)
                .append(" | ").append(b == null ? "–" : b).append(" |\n");
    }
}

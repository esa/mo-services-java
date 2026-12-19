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
package esa.mo.testbed.transport;

import esa.mo.testbed.transport.adapter.LoopbackAdapter;
import esa.mo.testbed.transport.perf.FlowSpec;
import esa.mo.testbed.transport.perf.Json;
import esa.mo.testbed.transport.perf.MarkdownReport;
import esa.mo.testbed.transport.perf.Pattern;
import esa.mo.testbed.transport.perf.PerformanceSuite;
import esa.mo.testbed.transport.perf.ReportComparison;
import esa.mo.testbed.transport.perf.Reports;
import esa.mo.testbed.transport.perf.Results;
import esa.mo.testbed.transport.perf.Scenario;
import esa.mo.testbed.transport.perf.Sweep;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.BeforeClass;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Reports survive a JSON round trip, render, and compare; profiling and sweeps
 * produce their sections. Uses one short profiled run over the loopback.
 */
public class ReportTest {

    private static Map<String, Object> report;
    private static Path directory;
    private static volatile long busySum;

    @BeforeClass
    public static void runShortSuite() throws Exception {
        directory = Files.createTempDirectory("transport-report-test");
        final Scenario scenario = Scenario.builder("short").warmupMillis(300).measureMillis(2500)
                .flow(FlowSpec.builder("send").size(512).threads(2).build())
                .flow(FlowSpec.builder("request").pattern(Pattern.REQUEST).rate(200).build())
                .build();
        final Sweep sweep = new Sweep("threads", "Threads over one link.", "threads", new int[]{1, 2},
                n -> Scenario.builder("threads-" + n).warmupMillis(100).measureMillis(500)
                        .flow(FlowSpec.builder("send").threads(n).build()).build(), "send");
        // The loopback flows hand each message from thread to thread: they are
        // parked, or reading the clock, nearly all the time, and the CPU sampler
        // records neither, so a run can end with no samples. A thread computing
        // in Java code makes the profile's samples certain.
        final AtomicBoolean running = new AtomicBoolean(true);
        final Thread busy = new Thread(() -> {
            final long[] values = new long[64];
            long sum = 0;
            while (running.get()) {
                for (int i = 0; i < values.length; i++) {
                    values[i] = (sum * i) ^ (sum >>> 3);
                    sum += Long.bitCount(values[i]);
                }
            }
            busySum = sum;
        }, "report-test-busy");
        busy.setDaemon(true);
        busy.start();
        try {
            report = PerformanceSuite.run(new LoopbackAdapter(), "test",
                    Collections.singletonList(scenario), Collections.singletonList(sweep), directory);
        } finally {
            running.set(false);
            busy.join();
        }
    }

    @Test
    public void jsonRoundTripPreservesEverything() {
        final Map<String, Object> sample = new LinkedHashMap<String, Object>();
        sample.put("text", "quote \" backslash \\ newline \n tab \t unicode µ");
        sample.put("integer", 42);
        sample.put("negative", -7L);
        sample.put("decimal", 3.25);
        sample.put("whole", 2.0);
        sample.put("truth", true);
        sample.put("nothing", null);
        sample.put("list", Arrays.asList(1, "two", Collections.emptyMap(), Collections.emptyList()));
        final String json = Json.write(sample);
        assertEquals(json, Json.write(Json.read(json)));
        assertEquals("quote \" backslash \\ newline \n tab \t unicode µ", Results.get(Json.read(json), "text"));
        assertEquals(2.0, Results.number(Json.read(json), "whole"), 0);
    }

    @Test
    public void writtenReportReadsBackAndRendersTheSame() throws Exception {
        final Path json = Reports.write(report, directory);
        assertTrue(Files.exists(json));
        assertTrue(Files.exists(directory.resolve(json.getFileName().toString().replace(".json", ".md"))));
        final Map<String, Object> read = Reports.read(json);
        assertEquals(MarkdownReport.render(report), MarkdownReport.render(read));
    }

    @Test
    public void markdownHasEverySection() {
        final String md = MarkdownReport.render(report);
        for (final String expected : new String[]{"## Overview", "## short", "Where the time goes",
            "Behind schedule", "Cost:", "Wire:", "Profile (recording", "Hot project code", "## Scaling",
            "### threads", "## Reading the numbers"}) {
            assertTrue("missing: " + expected, md.contains(expected));
        }
    }

    @Test
    public void profilingRecordsSamples() {
        final Object profile = Results.get(Results.scenario(report, "short"), "profile");
        assertTrue("CPU samples", Results.number(profile, "cpuSamples") > 0);
        assertTrue("hot methods", !Results.list(profile, "hotMethods").isEmpty());
        assertTrue("recording file", Files.exists(directory.resolve(
                String.valueOf(Results.get(profile, "recording")))));
    }

    @Test
    public void sweepReportsEveryPoint() {
        final Object sweep = Results.list(report, "sweeps").get(0);
        final List<Object> points = Results.list(sweep, "points");
        assertEquals(2, points.size());
        assertTrue(Results.number(points.get(1), "throughputPerSecond") > 0);
        assertEquals(1.0, Results.number(points.get(0), "efficiency"), 0);
    }

    @Test
    public void kneeIsWhereEfficiencyDrops() {
        final int[] values = {1, 2, 4, 8};
        assertNull(Sweep.knee(values, new double[]{100, 200, 400, 800}));
        assertEquals(Integer.valueOf(4), Sweep.knee(values, new double[]{100, 190, 250, 260}));
        assertEquals(0.625, Sweep.efficiency(values, new double[]{100, 190, 250, 260}, 2), 1e-9);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void comparisonMarksChanges() {
        final Map<String, Object> candidate = (Map<String, Object>) Json.read(Json.write(report));
        final Map<String, Object> flow = (Map<String, Object>) Results.flow(
                Results.scenario(candidate, "short"), "send");
        flow.put("deliveredPerSecond", 2 * Results.number(flow, "deliveredPerSecond"));
        final Map<String, Object> lag = (Map<String, Object>) Results.get(flow, "latency.lag");
        lag.put("p99Micros", 3 * Results.number(lag, "p99Micros"));
        final String md = ReportComparison.render(report, candidate, ReportComparison.DEFAULT_THRESHOLD_PERCENT);
        assertTrue(md.contains("better +100.0%"));
        assertTrue(md.contains("**worse** +200.0%"));
        assertTrue(md.contains("~ +0.0%"));
        assertTrue(md.contains("## Scaling"));
    }
}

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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

/**
 * A scaling curve: one scenario run at several values of a parameter (threads,
 * connections, message size...), reporting one flow's throughput and latency
 * at each.
 *
 * <p>
 * The curve's <b>efficiency</b> at a value is the throughput gained relative to
 * the parameter's growth from the first value: 1 means doubling the parameter
 * doubled the throughput. The <b>knee</b> is the first value where efficiency
 * falls below {@value #KNEE_EFFICIENCY}: where adding parallelism stops paying,
 * usually because of contention or a saturated resource, and so a place to look
 * for an optimisation.
 */
public final class Sweep {

    public static final double KNEE_EFFICIENCY = 0.7;

    private final String name;
    private final String description;
    private final String parameter;
    private final int[] values;
    private final IntFunction<Scenario> scenarioAt;
    private final String flow;

    /**
     * @param name The sweep's name, unique within a report.
     * @param description What it measures.
     * @param parameter The name of the varied parameter.
     * @param values The values, ascending.
     * @param scenarioAt Builds the scenario for a value.
     * @param flow The flow whose throughput and latency are reported.
     */
    public Sweep(final String name, final String description, final String parameter,
            final int[] values, final IntFunction<Scenario> scenarioAt, final String flow) {
        if (values.length == 0) {
            throw new IllegalArgumentException("A sweep needs values");
        }
        this.name = name;
        this.description = description;
        this.parameter = parameter;
        this.values = values.clone();
        this.scenarioAt = scenarioAt;
        this.flow = flow;
    }

    public String name() {
        return name;
    }

    /**
     * @param values The parameter values, ascending.
     * @param throughputs The throughput at each value.
     * @param i A point.
     * @return The throughput gained from the first point relative to the
     * parameter's growth; NaN if the first throughput is not positive.
     */
    public static double efficiency(final int[] values, final double[] throughputs, final int i) {
        if (!(throughputs[0] > 0)) {
            return Double.NaN;
        }
        return (throughputs[i] / throughputs[0]) / ((double) values[i] / values[0]);
    }

    /**
     * @return The first value after the first whose efficiency is below
     * {@value #KNEE_EFFICIENCY}, or null if scaling stays efficient.
     */
    public static Integer knee(final int[] values, final double[] throughputs) {
        for (int i = 1; i < values.length; i++) {
            if (efficiency(values, throughputs, i) < KNEE_EFFICIENCY) {
                return values[i];
            }
        }
        return null;
    }

    /**
     * @param runner Runs each point.
     * @return The curve, for reports.
     */
    public Map<String, Object> run(final ScenarioRunner runner) throws Exception {
        final List<Object> points = new ArrayList<Object>();
        final double[] throughputs = new double[values.length];
        double peak = -1;
        int peakAt = values[0];
        for (int i = 0; i < values.length; i++) {
            final int value = values[i];
            final Map<String, Object> result = runner.run(scenarioAt.apply(value));
            final Object flowResult = Results.flow(result, flow);
            double throughput = Results.number(flowResult, "exchangesPerSecond");
            final boolean exchanges = !Double.isNaN(throughput);
            if (!exchanges) {
                throughput = Results.number(flowResult, "deliveredPerSecond");
            }
            final String latency = exchanges ? "latency.roundTrip" : "latency.lag";
            final Map<String, Object> point = new LinkedHashMap<String, Object>();
            point.put(parameter, value);
            point.put("throughputPerSecond", throughput);
            point.put("p50Micros", Results.number(flowResult, latency + ".p50Micros"));
            point.put("p99Micros", Results.number(flowResult, latency + ".p99Micros"));
            point.put("cpuMicrosPerMessage", Results.number(result, "cost.cpuMicrosPerMessage"));
            point.put("cpuCoresBusy", Results.number(result, "cost.cpuCoresBusy"));
            throughputs[i] = throughput;
            point.put("efficiency", FlowRecorder.round(efficiency(values, throughputs, i)));
            if (throughput > peak) {
                peak = throughput;
                peakAt = value;
            }
            points.add(point);
        }
        final Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("name", name);
        map.put("description", description);
        map.put("parameter", parameter);
        map.put("flow", flow);
        map.put("points", points);
        map.put("knee", knee(values, throughputs));
        map.put("peakAt", peakAt);
        map.put("peakThroughputPerSecond", peak);
        return map;
    }
}

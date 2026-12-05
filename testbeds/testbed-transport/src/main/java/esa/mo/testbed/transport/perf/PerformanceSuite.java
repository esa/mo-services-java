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

import esa.mo.testbed.transport.adapter.TransportAdapter;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Runs a suite's scenarios and sweeps over one transport and collects them into
 * a report.
 */
public final class PerformanceSuite {

    private static final Logger LOGGER = Logger.getLogger(PerformanceSuite.class.getName());

    private PerformanceSuite() {
    }

    /**
     * @param adapter The transport to measure.
     * @param suite The suite's name (see {@link Suites}).
     * @param profileDirectory Where to write profiling recordings of the
     * scenarios; null to run without profiling. Sweeps are never profiled.
     * @return The report.
     */
    public static Map<String, Object> run(final TransportAdapter adapter, final String suite,
            final Path profileDirectory) throws Exception {
        return run(adapter, suite, Suites.scenarios(suite), Suites.sweeps(suite), profileDirectory);
    }

    /**
     * Runs the given scenarios and sweeps, for custom suites.
     */
    public static Map<String, Object> run(final TransportAdapter adapter, final String suite,
            final List<Scenario> scenarios, final List<Sweep> sweeps, final Path profileDirectory)
            throws Exception {
        final Map<String, Object> report = Reports.create(suite, adapter.name());
        final ScenarioRunner runner = new ScenarioRunner(adapter, profileDirectory);
        for (final Scenario scenario : scenarios) {
            LOGGER.info(() -> adapter.name() + ": running " + scenario.name());
            Reports.addScenario(report, runner.run(scenario));
        }
        final ScenarioRunner sweepRunner = new ScenarioRunner(adapter, null);
        for (final Sweep sweep : sweeps) {
            LOGGER.info(() -> adapter.name() + ": running sweep " + sweep.name());
            Reports.addSweep(report, sweep.run(sweepRunner));
        }
        return report;
    }
}

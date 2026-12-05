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

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Reads values out of results and reports, which are plain maps and lists
 * (freshly measured, or read back from JSON). A missing value reads as null
 * rather than failing, since not every result has every measurement.
 */
public final class Results {

    private Results() {
    }

    /**
     * @param root A map.
     * @param path Keys, separated by dots. A key may itself contain dots (as
     * transport metric names may): at each level, a key equal to the rest of
     * the path is taken first.
     * @return The value, or null if any step is missing.
     */
    public static Object get(final Object root, final String path) {
        Object current = root;
        String rest = path;
        while (true) {
            if (!(current instanceof Map)) {
                return null;
            }
            final Map<?, ?> map = (Map<?, ?>) current;
            if (map.containsKey(rest)) {
                return map.get(rest);
            }
            final int dot = rest.indexOf('.');
            if (dot < 0) {
                return null;
            }
            current = map.get(rest.substring(0, dot));
            rest = rest.substring(dot + 1);
        }
    }

    /**
     * @return The number at the path, or NaN if missing or not a number.
     */
    public static double number(final Object root, final String path) {
        final Object value = get(root, path);
        return (value instanceof Number) ? ((Number) value).doubleValue() : Double.NaN;
    }

    /**
     * @return The list at the path, or an empty list.
     */
    @SuppressWarnings("unchecked")
    public static List<Object> list(final Object root, final String path) {
        final Object value = get(root, path);
        return (value instanceof List) ? (List<Object>) value : Collections.emptyList();
    }

    /**
     * @param scenarioResult One scenario's results.
     * @param name A flow's name.
     * @return The flow's results, or null.
     */
    public static Object flow(final Object scenarioResult, final String name) {
        for (final Object flow : list(scenarioResult, "flows")) {
            if (name.equals(get(flow, "name"))) {
                return flow;
            }
        }
        return null;
    }

    /**
     * @param report A report.
     * @param name A scenario's name.
     * @return The scenario's results, or null.
     */
    public static Object scenario(final Object report, final String name) {
        for (final Object scenario : list(report, "scenarios")) {
            if (name.equals(get(scenario, "name"))) {
                return scenario;
            }
        }
        return null;
    }
}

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
package esa.mo.testbed.transport.adapter;

import java.util.ArrayList;
import java.util.List;

/**
 * Looks up adapters by name. Besides the built-in names, any class implementing
 * {@link TransportAdapter} with a public no-argument constructor can be named
 * by its fully qualified class name, so a new transport's adapter needs no
 * change here.
 */
public final class Adapters {

    /**
     * The adapter names known without a class name.
     */
    public static final String BUILT_IN = "loopback, tcp, rmi, zmtp";

    private Adapters() {
    }

    /**
     * @param name A built-in name or a fully qualified adapter class name.
     * @return A new adapter.
     * @throws IllegalArgumentException If the name is not an adapter.
     */
    public static TransportAdapter byName(final String name) {
        switch (name.trim()) {
            case "loopback":
                return new LoopbackAdapter();
            case "tcp":
                return new TCPIPAdapter();
            case "rmi":
                return new RMIAdapter();
            case "zmtp":
                return new ZMTPAdapter();
            default:
                return byClassName(name.trim());
        }
    }

    /**
     * @param names Comma-separated adapter names.
     * @return One adapter per name, in order.
     */
    public static List<TransportAdapter> list(final String names) {
        final List<TransportAdapter> adapters = new ArrayList<TransportAdapter>();
        for (final String name : names.split(",")) {
            if (!name.trim().isEmpty()) {
                adapters.add(byName(name));
            }
        }
        return adapters;
    }

    private static TransportAdapter byClassName(final String className) {
        try {
            final Object instance = Class.forName(className).getConstructor().newInstance();
            if (instance instanceof TransportAdapter) {
                return (TransportAdapter) instance;
            }
            throw new IllegalArgumentException(className + " is not a TransportAdapter");
        } catch (ReflectiveOperationException ex) {
            throw new IllegalArgumentException("Unknown adapter '" + className
                    + "': use one of " + BUILT_IN + " or an adapter class name", ex);
        }
    }
}

/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO MAL Java Implementation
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
package esa.mo.mal.impl.transport;

/**
 * The diagnostics of a transport's reliability, for the tests of other
 * packages: the reliability itself is package-private.
 */
public final class ReliabilityProbe {

    private ReliabilityProbe() {
    }

    /**
     * @param transport A transport.
     * @return True if its reliability is on.
     */
    public static boolean isOn(final ChainTransport transport) {
        return transport.reliability() != null;
    }

    /**
     * @param transport A transport with reliability on.
     * @return The messages sent and not yet acknowledged.
     */
    public static int unacknowledged(final ChainTransport transport) {
        return transport.reliability().unacknowledged();
    }

    /**
     * @param transport A transport with reliability on.
     * @return The retransmissions made.
     */
    public static long retransmissions(final ChainTransport transport) {
        return transport.reliability().retransmissions();
    }

    /**
     * @param transport A transport with reliability on.
     * @return The duplicates received and not delivered.
     */
    public static long duplicates(final ChainTransport transport) {
        return transport.reliability().duplicates();
    }

    /**
     * @param transport A transport with reliability on.
     * @return The acknowledgements sent.
     */
    public static long acknowledgements(final ChainTransport transport) {
        return transport.reliability().acknowledgements();
    }

    /**
     * @param transport A transport with reliability on.
     * @return The messages given up.
     */
    public static long failures(final ChainTransport transport) {
        return transport.reliability().failures();
    }
}

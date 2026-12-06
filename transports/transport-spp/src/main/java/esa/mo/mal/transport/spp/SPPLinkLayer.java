/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO SPP Transport Framework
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
package esa.mo.mal.transport.spp;

import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;

/**
 * What a concrete SPP transport supplies to an {@link SPPBinding}: the
 * {@link LinkDriver} that carries its Space Packets, its transport address
 * and, where its addressing differs from the binding's, the APID qualifier of
 * received packets and the naming of endpoints.
 *
 * <p>
 * The link driver's contract: each frame sent on a link holds the Space
 * Packets of one message, back to back (see {@link SPPBinding#packets}), and
 * each frame received is one Space Packet.
 */
public interface SPPLinkLayer {

    /**
     * Creates the link driver that carries the Space Packets. Called once, when
     * the transport is initialised.
     *
     * @return The driver, not yet receiving.
     * @throws MALException If the driver cannot be created.
     */
    LinkDriver createLinkDriver() throws MALException;

    /**
     * @return The transport address: the part of the transport's URIs before
     * the routing part.
     * @throws MALException If it cannot be determined.
     */
    String address() throws MALException;

    /**
     * @param source A link packets are received on.
     * @param configured The configured APID qualifier.
     * @return The APID qualifier of the packets received on the link; by
     * default the configured one.
     */
    default int apidQualifierOf(final Link source, final int configured) {
        return configured;
    }

    /**
     * @param standard The routing name the binding gives an endpoint
     * ({@code <qualifier>/<apid>[/<id>]}).
     * @return The endpoint's routing name; by default the standard one.
     */
    default String routingName(final String standard) {
        return standard;
    }

    /**
     * @param uriValue A URI of the transport.
     * @param standard The routing part the binding takes from it (everything
     * after the protocol).
     * @return The routing part of the URI; by default the standard one.
     */
    default String routingPart(final String uriValue, final String standard) {
        return standard;
    }
}

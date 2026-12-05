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

import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;

/**
 * One receiving driver opened by a {@link TransportAdapter}.
 */
public interface TransportNode extends AutoCloseable {

    /**
     * @return The node's driver, receiving into the sink it was opened with.
     */
    LinkDriver driver();

    /**
     * @return The address other nodes connect to.
     */
    URI address();

    /**
     * Closes the driver and every link it opened. Idempotent.
     */
    @Override
    void close();
}

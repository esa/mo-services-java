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

import esa.mo.mal.transport.rmi.RMILinkDriver;
import java.nio.ByteBuffer;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;

/**
 * The RMI transport. Each node is a registry on the first free port from 1024
 * with the receiver bound in it. One remote call carries one frame, so frames
 * need no delimiting and test bytes are sent as they are.
 */
public final class RMIAdapter implements TransportAdapter {

    @Override
    public String name() {
        return "rmi";
    }

    @Override
    public TransportNode openNode(final InboundSink sink) throws MALException {
        final RMILinkDriver driver = RMILinkDriver.open();
        driver.listen(sink);
        final URI address = driver.address();
        return new TransportNode() {
            @Override
            public LinkDriver driver() {
                return driver;
            }

            @Override
            public URI address() {
                return address;
            }

            @Override
            public void close() {
                driver.close();
            }
        };
    }

    @Override
    public ByteBuffer frame(final ByteBuffer payload) {
        return payload.duplicate();
    }

    @Override
    public ByteBuffer payload(final ByteBuffer frame) {
        return frame.duplicate();
    }

    @Override
    public URI unreachableAddress() {
        return new URI(RMILinkDriver.SCHEME + "127.0.0.1:1/1");
    }

    @Override
    public boolean reportsPeerClose() {
        return false;
    }
}

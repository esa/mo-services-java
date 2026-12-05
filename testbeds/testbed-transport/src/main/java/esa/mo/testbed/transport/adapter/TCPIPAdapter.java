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

import esa.mo.mal.transport.tcpip.TCPIPLinkDriver;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;

/**
 * The MAL/TCP transport on the loopback interface. Each node listens on an
 * ephemeral port. Frames carry the binding's 4-byte big-endian total length
 * first, which the link uses to delimit them.
 */
public final class TCPIPAdapter implements TransportAdapter {

    private static final int LENGTH_FIELD_BYTES = 4;

    @Override
    public String name() {
        return "tcp";
    }

    @Override
    public TransportNode openNode(final InboundSink sink) throws MALException {
        final InetAddress loopback = InetAddress.getLoopbackAddress();
        final TCPIPLinkDriver driver = TCPIPLinkDriver.server(new InetSocketAddress(loopback, 0));
        driver.listen(sink);
        final URI address = new URI(TCPIPLinkDriver.SCHEME + loopback.getHostAddress() + ":"
                + driver.localPort());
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
                try {
                    driver.close();
                } catch (MALException ex) {
                    // Closing is best effort; the sockets are released anyway.
                }
            }
        };
    }

    @Override
    public ByteBuffer frame(final ByteBuffer payload) {
        final int length = LENGTH_FIELD_BYTES + payload.remaining();
        final ByteBuffer frame = ByteBuffer.allocate(length);
        frame.putInt(length);
        frame.put(payload.duplicate());
        frame.flip();
        return frame;
    }

    @Override
    public ByteBuffer payload(final ByteBuffer frame) {
        final ByteBuffer view = frame.duplicate();
        view.position(view.position() + LENGTH_FIELD_BYTES);
        return view.slice();
    }

    @Override
    public URI unreachableAddress() {
        return new URI(TCPIPLinkDriver.SCHEME + "127.0.0.1:1");
    }

    @Override
    public boolean reportsPeerClose() {
        return true;
    }
}

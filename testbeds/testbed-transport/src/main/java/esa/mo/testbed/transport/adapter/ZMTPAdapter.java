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

import esa.mo.mal.transport.zmtp.ZMTPLinkDriver;
import esa.mo.mal.transport.zmtp.ZMTPURIMapping;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.util.HashMap;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;
import org.zeromq.ZContext;

/**
 * The ZMTP (ZeroMQ) transport on the loopback interface, with the default
 * address mapping. Each node has its own ZeroMQ context and a receiving socket
 * on a free port. Messages need no delimiting, so test bytes are sent as they
 * are.
 *
 * <p>
 * ZeroMQ connects asynchronously, so connecting to an absent peer does not
 * fail: there is no unreachable address to test with.
 */
public final class ZMTPAdapter implements TransportAdapter {

    @Override
    public String name() {
        return "zmtp";
    }

    @Override
    public TransportNode openNode(final InboundSink sink) throws MALException {
        final String local = ZMTPLinkDriver.SCHEME + "127.0.0.1:" + freePort();
        final ZMTPLinkDriver driver = new ZMTPLinkDriver(new ZContext(1), true,
                new ZMTPURIMapping(new HashMap<String, String>()), local);
        driver.listen(sink);
        final URI address = new URI(local);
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

    private static int freePort() throws MALException {
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return probe.getLocalPort();
        } catch (IOException ex) {
            throw new MALException("No free port", ex);
        }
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
        return null;
    }

    @Override
    public boolean reportsPeerClose() {
        return false;
    }
}

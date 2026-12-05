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

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Map;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;

/**
 * What the transport testbed needs to know about a transport: how to open a
 * node, and how to put test bytes into a frame its links accept. Implementing
 * this interface is all a transport needs to run the contract tests and the
 * performance harness.
 *
 * <p>
 * A node is one driver that receives at an address; nodes reach each other with
 * {@code driver().connect(address)}. Every node receives, including the one
 * that initiates traffic, so that transports whose links only send (no
 * {@code DUPLEX} capability) can still answer by connecting back.
 */
public interface TransportAdapter {

    /**
     * @return A short identifier, used in test names and report file names.
     */
    String name();

    /**
     * Opens a node: creates a driver and starts it receiving into the sink.
     *
     * @param sink Receives every frame and link closure of the node. Must not
     * be null.
     * @return The open node.
     * @throws Exception If the node cannot be opened.
     */
    TransportNode openNode(InboundSink sink) throws Exception;

    /**
     * Wraps test bytes into a frame this transport's links accept, for example
     * by prefixing a length field the link uses to delimit frames.
     *
     * @param payload The test bytes, from position to limit.
     * @return The frame to pass to {@code Link.send}.
     */
    ByteBuffer frame(ByteBuffer payload);

    /**
     * The inverse of {@link #frame(ByteBuffer)}.
     *
     * @param frame A frame as delivered to an inbound sink.
     * @return The test bytes it carries, as a view or copy.
     */
    ByteBuffer payload(ByteBuffer frame);

    /**
     * @return An address at which no node receives, for the connection-failure
     * test; or null if the transport connects lazily (asynchronously, or store
     * and forward), so that connecting never fails at once.
     */
    URI unreachableAddress();

    /**
     * @return Whether the driver reports a peer's closing of a link to the
     * receiving side's sink ({@code onClosed}). Connection-oriented transports
     * do; transports without connections may not.
     */
    boolean reportsPeerClose();

    /**
     * Extension point: transport-specific measurements, sampled before and
     * after each measured interval and reported as differences. The default
     * reports nothing.
     *
     * @return The current values of the transport's own counters, by name.
     */
    default Map<String, Double> metrics() {
        return Collections.emptyMap();
    }
}

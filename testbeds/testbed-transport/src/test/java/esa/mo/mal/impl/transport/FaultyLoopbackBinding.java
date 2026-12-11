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

import esa.mo.mal.impl.transport.body.LazyMessageBody;
import esa.mo.mal.impl.transport.chain.ChainSettings;
import esa.mo.testbed.transport.adapter.LoopbackAdapter;
import esa.mo.testbed.transport.adapter.TransportNode;
import esa.mo.testbed.transport.emulation.FaultInjectingDriver;
import esa.mo.testbed.transport.emulation.LinkFaults;
import java.io.ByteArrayInputStream;
import java.util.Map;
import java.util.logging.Level;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.encoding.MALElementInputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.Link;

/**
 * A binding over in-memory links with a {@link FaultInjectingDriver} between
 * the transport and its links, so that a test can lose, duplicate or reorder
 * the frames the transport sends. Each message is one frame holding its
 * header and body. The protocol is the loopback links' own scheme, so that a
 * peer's root URI is its link address.
 */
final class FaultyLoopbackBinding implements TransportBinding {

    /**
     * The protocol.
     */
    static final String PROTOCOL = "loop";
    /**
     * The prefix of the chain settings.
     */
    static final String PREFIX = "test.loop.";

    private final LinkFaults faults;
    private final ChainSettings settings;
    private TransportContext context;
    private TransportNode node;
    private PeerChannels channels;

    /**
     * @param faults The faults applied to the frames this transport sends.
     * @param properties The transport's properties.
     * @throws MALException If a chain setting is invalid.
     */
    FaultyLoopbackBinding(final LinkFaults faults, final Map<String, String> properties)
            throws MALException {
        this.faults = faults;
        this.settings = ChainSettings.parse(properties, PREFIX);
    }

    @Override
    public ChainSettings chainSettings() {
        return settings;
    }

    @Override
    public char serviceDelimiter() {
        return '/';
    }

    @Override
    public boolean supportsRouting() {
        return false;
    }

    @Override
    public synchronized void open(final TransportContext transportContext) throws MALException {
        this.context = transportContext;
        try {
            this.node = new LoopbackAdapter().openNode((link, frame) -> {
                // Replaced by the channels' sink when they start.
            });
        } catch (Exception ex) {
            throw new MALException("Cannot open a loopback node", ex);
        }
        this.channels = new PeerChannels(transportContext,
                new FaultInjectingDriver(node.driver(), faults), settings, this::decode);
    }

    @Override
    public synchronized String address() {
        final String uri = node.address().getValue();
        return uri.substring(uri.indexOf("://") + 3);
    }

    @Override
    public synchronized void start() throws MALException {
        channels.start();
    }

    @Override
    public synchronized ChainChannel connect(final MALMessageHeader header,
            final String remoteRootURI) throws MALException {
        return channels.connect(remoteRootURI);
    }

    @Override
    public byte[] encode(final String destinationRootURI, final String destinationURI,
            final String targetURI, final TransportMessage message) throws Exception {
        return message.internalEncodeByteMessage();
    }

    @Override
    public synchronized void close() throws MALException {
        if (channels != null) {
            channels.close();
        }
        if (node != null) {
            node.close();
        }
    }

    private TransportMessage decode(final byte[] frame, final Link source) {
        try {
            final MALElementStreamFactory factory = context.getStreamFactory();
            final MALElementInputStream input = factory.createInputStream(
                    new ByteArrayInputStream(frame));
            final MALMessageHeader header = input.readHeader(new MALMessageHeader());
            return new TransportMessage(header,
                    LazyMessageBody.createMessageBody(header, factory, input), factory,
                    context.getProperties());
        } catch (MALException | RuntimeException ex) {
            ChainTransport.LOGGER.log(Level.WARNING, "Cannot decode a frame from "
                    + source.remote(), ex);
            return null;
        }
    }
}

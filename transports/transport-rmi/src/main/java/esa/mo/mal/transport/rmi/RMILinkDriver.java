/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO RMI Transport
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
package esa.mo.mal.transport.rmi;

import java.nio.ByteBuffer;
import java.rmi.NoSuchObjectException;
import java.rmi.NotBoundException;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;

/**
 * The RMI {@link LinkDriver}: a registry on the first free port from 1024, an
 * exported {@link RMIReceiveInterface} bound in it under the port number, and
 * one {@link RMILink} per peer for outgoing calls.
 *
 * <p>
 * RMI does not identify the calling peer, so every inbound frame arrives on one
 * receive-only link, {@link #inboundLink()}. Replies are not sent back over it:
 * the transport makes its own call to the sender's registry, as before.
 *
 * <p>
 * Capabilities: one synchronous call per frame, serialised per link, so frames
 * are ORDERED and FRAMED; a call either completes or fails at the sender, so
 * delivery is RELIABLE. RMI is not DUPLEX (no reply path on a link) and not
 * STREAMING.
 *
 * <p>
 * Opening the driver installs the transport's deserialization filter
 * ({@link RMISerialFilter}), which guards the peer lookups it performs.
 */
public final class RMILinkDriver implements LinkDriver {

    /**
     * The URI scheme of RMI peers.
     */
    public static final String SCHEME = "rmi://";

    private static final Logger LOGGER = Logger.getLogger(RMILinkDriver.class.getName());
    private static final int FIRST_PORT = 1024;
    private static final CapabilitySet CAPABILITIES = CapabilitySet.of(Capability.ORDERED,
            Capability.RELIABLE, Capability.FRAMED);

    private final Registry registry;
    private final int port;
    private final InboundLink inboundLink;
    private Receiver receiver;
    private boolean closed;

    private RMILinkDriver(final Registry registry, final int port) {
        this.registry = registry;
        this.port = port;
        this.inboundLink = new InboundLink(new URI(SCHEME + "localhost:" + port + "/" + port));
    }

    /**
     * Creates the registry on the first free port from 1024.
     *
     * @return The driver, not yet receiving.
     */
    public static RMILinkDriver open() {
        RMISerialFilter.install();
        int candidate = FIRST_PORT;
        while (true) {
            try {
                return new RMILinkDriver(LocateRegistry.createRegistry(candidate), candidate);
            } catch (RemoteException inUse) {
                ++candidate;
            }
        }
    }

    /**
     * @return The registry port; the receiver is bound under this number.
     */
    public int port() {
        return port;
    }

    /**
     * @return The URI peers on this host use to reach this driver's receiver.
     */
    public URI address() {
        return inboundLink.remote();
    }

    /**
     * @return The receive-only link every inbound frame arrives on.
     */
    Link inboundLink() {
        return inboundLink;
    }

    @Override
    public String protocol() {
        return "rmi";
    }

    @Override
    public CapabilitySet capabilities() {
        return CAPABILITIES;
    }

    @Override
    public Link connect(final URI remote, final Map<String, ?> properties) throws MALException {
        return new RMILink(remote, RMILink.lookup(remote));
    }

    /**
     * Exports the receiver and binds it in the registry, so peers can call it.
     */
    @Override
    public synchronized void listen(final InboundSink sink) throws MALException {
        if (closed || receiver != null) {
            throw new MALException("RMI driver is " + (closed ? "closed" : "already receiving"));
        }
        try {
            receiver = new Receiver(sink, inboundLink);
            registry.rebind(String.valueOf(port), receiver);
            LOGGER.log(Level.INFO, "RMI Bound to registry on port {0}", port);
        } catch (RemoteException ex) {
            throw new MALException("Error initialising RMI connection", ex);
        }
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            registry.unbind(String.valueOf(port));
        } catch (NotBoundException | RemoteException ex) {
            // Not bound or already gone: nothing to release.
        }
        unexport(receiver);
        unexport(registry);
        receiver = null;
    }

    private static void unexport(final java.rmi.Remote object) {
        if (object == null) {
            return;
        }
        try {
            UnicastRemoteObject.unexportObject(object, true);
        } catch (NoSuchObjectException ex) {
            // Already unexported.
        }
    }

    /**
     * The exported receiver: hands each call's bytes to the sink.
     */
    private static final class Receiver extends UnicastRemoteObject implements RMIReceiveInterface {

        private static final long serialVersionUID = 0x1000001111101L;
        private final transient InboundSink sink;
        private final transient Link link;

        Receiver(final InboundSink sink, final Link link) throws RemoteException {
            this.sink = sink;
            this.link = link;
        }

        @Override
        public void receive(final byte[] message) {
            sink.onFrame(link, ByteBuffer.wrap(message));
        }
    }

    /**
     * The link inbound frames arrive on. It cannot send: RMI has no reply path
     * on a call, so the transport replies through a link to the peer.
     */
    private static final class InboundLink implements Link {

        private final URI local;

        InboundLink(final URI local) {
            this.local = local;
        }

        @Override
        public void send(final ByteBuffer frame) throws MALException {
            throw new MALException("The RMI inbound link is receive-only");
        }

        @Override
        public URI remote() {
            return local;
        }

        @Override
        public void close() {
            // Nothing held: the driver owns the registry and receiver.
        }
    }
}

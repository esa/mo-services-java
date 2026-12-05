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

import java.io.IOException;
import java.net.MalformedURLException;
import java.nio.ByteBuffer;
import java.rmi.Naming;
import java.rmi.NotBoundException;
import java.rmi.RemoteException;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.Link;

/**
 * An outgoing link to one RMI peer: the peer's exported
 * {@link RMIReceiveInterface}, looked up in its registry. Sending a frame is one
 * synchronous remote call, so RMI itself delimits the frame; no framing is
 * added.
 *
 * <p>
 * RMI is half-duplex per link: a peer never answers over the call it received
 * but makes its own call to the sender's registry. So this link only sends.
 *
 * <p>
 * As the released {@code RMIMessageSender}: a cached stub that has expired
 * (RemoteException) is looked up again once and the call retried. Only
 * {@code rmi://} URIs are looked up, so a peer cannot steer the lookup to
 * another scheme; the transport also installs the deserialization filter that
 * guards the lookup.
 */
final class RMILink implements Link {

    private final URI remote;
    private final Object lock = new Object();
    private RMIReceiveInterface stub;
    private boolean closed;

    RMILink(final URI remote, final RMIReceiveInterface stub) {
        this.remote = remote;
        this.stub = stub;
    }

    @Override
    public void send(final ByteBuffer frame) throws MALException {
        final byte[] bytes = toArray(frame);
        synchronized (lock) {
            if (closed) {
                throw new MALException("RMI link to " + remote + " is closed");
            }
            try {
                stub().receive(bytes);
            } catch (RemoteException first) {
                // A cached stub may have expired: look it up again, once.
                stub = null;
                try {
                    stub().receive(bytes);
                } catch (RemoteException | MALException again) {
                    throw new MALException("RMI call to " + remote + " failed", again);
                }
            }
        }
    }

    @Override
    public URI remote() {
        return remote;
    }

    @Override
    public void close() {
        synchronized (lock) {
            closed = true;
            stub = null;
        }
    }

    private RMIReceiveInterface stub() throws MALException {
        if (stub == null) {
            stub = lookup(remote);
        }
        return stub;
    }

    /**
     * Looks up a peer's receiver in its registry.
     *
     * @param remote An {@code rmi://} URI naming the peer's receiver.
     * @return The peer's receiver stub.
     * @throws MALException If the URI is not an RMI URI or the lookup fails; a
     * peer that is not bound has a {@link NotBoundException} as the cause.
     */
    static RMIReceiveInterface lookup(final URI remote) throws MALException {
        final String uri = remote.getValue();
        if (uri == null || !uri.startsWith(RMILinkDriver.SCHEME)) {
            throw new MALException("Not an RMI URI: " + uri);
        }
        try {
            return (RMIReceiveInterface) Naming.lookup(uri);
        } catch (NotBoundException | MalformedURLException ex) {
            throw new MALException("No RMI receiver at " + uri, ex);
        } catch (IOException | ClassCastException ex) {
            throw new MALException("RMI lookup of " + uri + " failed", ex);
        }
    }

    private static byte[] toArray(final ByteBuffer frame) {
        if (frame.hasArray() && frame.arrayOffset() == 0 && frame.position() == 0
                && frame.remaining() == frame.array().length) {
            return frame.array();
        }
        final byte[] copy = new byte[frame.remaining()];
        frame.duplicate().get(copy);
        return copy;
    }
}

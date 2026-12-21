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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.fail;

import java.util.concurrent.CompletableFuture;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;
import org.junit.Test;

/**
 * Tests when the {@link PeerTable} connects to a peer, and when the property
 * connectWhenConsumerOffline stops it.
 */
public class PeerTableTest {

    private static final String PEER = "maltcp://10.0.0.1:1024";

    /**
     * The property is about consumers that went away: a process that calls
     * a provider whose connection was lost, such as an App calling the
     * Supervisor after the Supervisor restarted, connects to it again.
     */
    @Test
    public void aRequestReconnectsToAProviderWhoseConnectionWasLost() throws Exception {
        final CountingOpener opener = new CountingOpener(0);
        final PeerTable peers = peers(false, opener);

        final ChainChannel first = peers.outgoing(request(), PEER);
        peers.closeConnection(PEER, first);
        peers.outgoing(request(), PEER);

        assertEquals("The provider was not connected to again", 2, opener.opened);
    }

    /**
     * A first connection that fails does not use up the connection to a
     * peer: the process may send to it before the peer listens.
     */
    @Test
    public void aFailedConnectionDoesNotStopTheNextOne() throws Exception {
        final CountingOpener opener = new CountingOpener(1);
        final PeerTable peers = peers(false, opener);

        try {
            peers.outgoing(reply(), PEER);
            fail("The first connection was expected to fail");
        } catch (MALTransmitErrorException expected) {
            // The peer is not listening yet
        }
        peers.outgoing(reply(), PEER);

        assertEquals("The peer was not connected to after a failed connection", 1, opener.opened);
    }

    /**
     * With the property false, a provider does not connect again to a
     * consumer whose connection was lost.
     */
    @Test
    public void aReplyDoesNotReconnectToAConsumerWhoseConnectionWasLost() throws Exception {
        final CountingOpener opener = new CountingOpener(0);
        final PeerTable peers = peers(false, opener);

        final ChainChannel first = peers.outgoing(reply(), PEER);
        peers.closeConnection(PEER, first);
        try {
            peers.outgoing(reply(), PEER);
            fail("The consumer that went away was connected to again");
        } catch (MALTransmitErrorException expected) {
            assertEquals(1, opener.opened);
        }
    }

    /**
     * With the property false, a consumer that connected in, and whose
     * connection was lost, is not connected to again either.
     */
    @Test
    public void aReplyDoesNotReconnectToAConsumerThatConnectedIn() throws Exception {
        final CountingOpener opener = new CountingOpener(0);
        final PeerTable peers = peers(false, opener);

        final StubChannel incoming = new StubChannel();
        peers.registerIncoming(incoming, request());
        peers.closeConnection(PEER, incoming);
        try {
            peers.outgoing(reply(), PEER);
            fail("The consumer that went away was connected to again");
        } catch (MALTransmitErrorException expected) {
            assertEquals(0, opener.opened);
        }
    }

    /**
     * By default, a consumer whose connection was lost is connected to again.
     */
    @Test
    public void byDefaultAReplyReconnectsToAConsumer() throws Exception {
        final CountingOpener opener = new CountingOpener(0);
        final PeerTable peers = peers(true, opener);

        final ChainChannel first = peers.outgoing(reply(), PEER);
        peers.closeConnection(PEER, first);
        final ChainChannel second = peers.outgoing(reply(), PEER);

        assertEquals(2, opener.opened);
        assertFalse(second.isClosed());
    }

    private static PeerTable peers(final boolean connectWhenConsumerOffline,
            final CountingOpener opener) {
        final TransportAddressing addressing = new TransportAddressing("maltcp", "://", '/', '@', false);
        return new PeerTable(addressing, connectWhenConsumerOffline, opener, lost -> {
        });
    }

    /**
     * @return A request from this process to the peer, which is its provider.
     */
    private static MALMessageHeader request() {
        return header(PEER, MALRequestOperation.REQUEST_STAGE);
    }

    /**
     * @return A reply from this process to the peer, which is its consumer.
     */
    private static MALMessageHeader reply() {
        return header("maltcp://10.0.0.2:1024", MALRequestOperation.REQUEST_RESPONSE_STAGE);
    }

    private static MALMessageHeader header(final String from, final UOctet stage) {
        return new MALMessageHeader(
                new Identifier(from),
                new Blob(new byte[0]),
                new Identifier(PEER),
                Time.now(),
                InteractionType.REQUEST,
                stage,
                1L,
                new UShort(1),
                new UShort(1),
                new UShort(1),
                new UOctet((short) 1),
                Boolean.FALSE,
                new NamedValueList());
    }

    /**
     * Opens stub channels, after failing a given number of times.
     */
    private static final class CountingOpener implements PeerTable.Opener {

        private int failuresLeft;
        private int opened;

        CountingOpener(final int failures) {
            this.failuresLeft = failures;
        }

        @Override
        public ChainChannel open(final MALMessageHeader header, final String remoteRootURI)
                throws MALException {
            if (failuresLeft > 0) {
                failuresLeft--;
                throw new MALException("Connection refused");
            }
            opened++;
            return new StubChannel();
        }
    }

    private static final class StubChannel implements ChainChannel {

        private volatile boolean closed;
        private volatile String remoteURI;

        @Override
        public CompletableFuture<Void> send(final MALMessage message,
                final CodecStage.Encoding encoding) {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public boolean isClosed() {
            return closed;
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public String getRemoteURI() {
            return remoteURI;
        }

        @Override
        public void setRemoteURI(final String remoteURI) {
            this.remoteURI = remoteURI;
        }
    }
}

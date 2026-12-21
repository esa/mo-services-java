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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinPool;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.DestinationUnknownException;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;

/**
 * The channel a transport keeps to each peer, by the peer's root URI: opened
 * on first use, replaced once it closes, registered from a duplex channel's
 * first received message, and dropped with a report of the lost peer when its
 * connection closes.
 */
final class PeerTable {

    private static final Logger LOGGER = ChainTransport.LOGGER;

    /**
     * Opens a channel to a peer.
     */
    @FunctionalInterface
    interface Opener {

        ChainChannel open(MALMessageHeader header, String remoteRootURI)
                throws MALException, MALTransmitErrorException;
    }

    private final TransportAddressing addressing;
    private final boolean connectWhenConsumerOffline;
    private final Opener opener;
    private final Consumer<String> peerLost;
    private final Map<String, ChainChannel> channels = new ConcurrentHashMap<>();
    /**
     * One lock per peer root URI, held while connecting to it, so that one slow
     * connection does not hold up sending to other peers.
     */
    private final Map<String, Object> connectLocks = new ConcurrentHashMap<>();
    /**
     * The root URIs of the peers that this transport was connected to, by
     * either side.
     */
    private final Set<String> connectedPeers = ConcurrentHashMap.newKeySet();

    /**
     * @param addressing The transport's addressing.
     * @param connectWhenConsumerOffline Whether a consumer that was connected
     * before, and whose connection was lost, is connected to again when a
     * reply is sent to it. The messages that start an interaction always
     * connect.
     * @param opener Opens a channel to a peer.
     * @param peerLost Told the root URI of each peer that is lost.
     */
    PeerTable(final TransportAddressing addressing, final boolean connectWhenConsumerOffline,
            final Opener opener, final Consumer<String> peerLost) {
        this.addressing = addressing;
        this.connectWhenConsumerOffline = connectWhenConsumerOffline;
        this.opener = opener;
        this.peerLost = peerLost;
    }

    /**
     * Returns the open channel to a peer, connecting if there is none.
     *
     * @param header The header of the message that needs the channel.
     * @param remoteRootURI The root URI of the peer.
     * @return The open channel.
     * @throws MALTransmitErrorException If the peer cannot be reached.
     */
    ChainChannel outgoing(final MALMessageHeader header, final String remoteRootURI)
            throws MALTransmitErrorException {
        ChainChannel channel = channels.get(remoteRootURI);
        if (channel != null && !channel.isClosed()) {
            return channel;
        }
        synchronized (connectLocks.computeIfAbsent(remoteRootURI, uri -> new Object())) {
            channel = channels.get(remoteRootURI);
            if (channel != null && !channel.isClosed()) {
                return channel;
            }
            if (!connectWhenConsumerOffline && InteractionStages.isReply(header)
                    && connectedPeers.contains(remoteRootURI)) {
                LOGGER.log(Level.FINE, "The connection to the consumer {0} was lost and the "
                        + "connectWhenConsumerOffline property prevents establishing a new one",
                        remoteRootURI);
                throw new MALTransmitErrorException(header, new DestinationUnknownException(null), null);
            }
            LOGGER.log(Level.INFO, "Establishing connection to: {0}", remoteRootURI);
            try {
                channel = opener.open(header, remoteRootURI);
            } catch (MALTransmitErrorException e) {
                throw e;
            } catch (MALException e) {
                LOGGER.log(Level.WARNING, "Could not connect to: " + remoteRootURI, e);
                throw new MALTransmitErrorException(header, new DestinationUnknownException(null), null);
            }
            channels.put(remoteRootURI, channel);
            connectedPeers.add(remoteRootURI);
            return channel;
        }
    }

    /**
     * Registers a duplex channel, on its first received message, as the
     * channel to the message's sender, unless an open channel to it exists
     * already.
     *
     * @param source The channel the message arrived on.
     * @param header The message's header.
     */
    void registerIncoming(final ChainChannel source, final MALMessageHeader header) {
        final String sourceRootURI = addressing.getRootURI(new URI(header.getFrom().getValue()));
        source.setRemoteURI(sourceRootURI);
        connectedPeers.add(sourceRootURI);
        channels.compute(sourceRootURI, (uri, current)
                -> (current == null || current.isClosed()) ? source : current);
    }

    /**
     * Drops the channel to a peer whose connection closed, and reports the
     * peer lost unless another open channel to it exists.
     *
     * @param uriTo The root URI of the peer, or null to take it from the
     * channel.
     * @param channel The channel that closed or failed, or null if not known.
     */
    void closeConnection(final String uriTo, final ChainChannel channel) {
        String localUriTo = uriTo;
        if ((localUriTo == null) && (channel != null)) {
            localUriTo = channel.getRemoteURI();
        }

        if (localUriTo != null) {
            final ChainChannel registered = channels.get(localUriTo);
            if (channel != null && registered != null && registered != channel
                    && !registered.isClosed()) {
                // An older connection to a peer that has since reconnected: the
                // peer is not lost, so its open channel is kept.
                LOGGER.log(Level.FINE, "Closed a superseded connection to {0}", localUriTo);
            } else {
                if (registered != null && channels.remove(localUriTo, registered)) {
                    // Closing a chain waits for its writer, which may be stuck on
                    // a stalled connection, so close it off this thread.
                    ForkJoinPool.commonPool().execute(registered::close);
                } else {
                    LOGGER.log(Level.WARNING,
                            "Could not locate associated data channel to close "
                            + "communications, perhaps it was closed before. URI : {0} ",
                            localUriTo);
                }
                peerLost.accept(localUriTo);
            }
        }

        if (channel != null) {
            channel.close();
        }
    }

    /**
     * Closes every channel.
     */
    void closeAll() {
        final List<ChainChannel> all = new ArrayList<>(channels.values());
        channels.clear();
        for (final ChainChannel channel : all) {
            channel.close();
        }
    }

    /**
     * @return The number of peers with a registered channel.
     */
    int size() {
        return channels.size();
    }
}

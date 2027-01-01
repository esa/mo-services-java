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
import java.util.Collections;
import java.util.LinkedHashMap;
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
 * The channels that a transport keeps to its peers, by the root URI of the peer.
 *
 * <p>
 * The channels that the transport opened lead to the address that it connected
 * to. They carry the messages that start an interaction. The channels that
 * the peers opened are kept apart, because their address is only what the first
 * message on them states. An answer is sent over the channel that the answered
 * message arrived on. Only an answer without one, which the user of an endpoint
 * created from the header alone, looks for a channel by the stated address.
 *
 * <p>
 * A channel is replaced once it closes, and dropped with a report of the lost
 * peer when its connection closes.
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

    /**
     * The maximum number of lost peers that are remembered. The peer that was
     * lost first is forgotten first, and is then connected to again.
     */
    static final int MAX_LOST_PEERS = 1024;
    /**
     * The maximum length of the root URI of a lost peer that is remembered.
     */
    static final int MAX_LOST_PEER_LENGTH = 512;

    private final TransportAddressing addressing;
    private final boolean connectWhenConsumerOffline;
    private final Opener opener;
    private final Consumer<String> peerLost;
    /**
     * The channels that this transport opened.
     */
    private final Map<String, ChainChannel> channels = new ConcurrentHashMap<>();
    /**
     * The channels that the peers opened, by the address that they state.
     */
    private final Map<String, ChainChannel> accepted = new ConcurrentHashMap<>();
    /**
     * One lock per peer root URI that is being connected to, so that one slow
     * connection does not hold up sending to other peers. The thread that
     * connected removes the lock.
     */
    private final Map<String, Object> connectLocks = new ConcurrentHashMap<>();
    /**
     * The root URIs of the peers whose connection, opened by either side, was
     * lost. Only filled when connectWhenConsumerOffline is false.
     */
    private final Set<String> lostPeers = Collections.synchronizedSet(
            Collections.newSetFromMap(new LostPeers()));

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
     * Returns the channel to send a message over.
     *
     * @param header The header of the message.
     * @param arrival For an answer, the channel that the answered message
     * arrived on; null if the message is not an answer, or if it is not known.
     * @param remoteRootURI The root URI of the peer.
     * @return The open channel.
     * @throws MALTransmitErrorException If the peer cannot be reached.
     */
    ChainChannel channelFor(final MALMessageHeader header, final ChainChannel arrival,
            final String remoteRootURI) throws MALTransmitErrorException {
        if (arrival != null) {
            if (!arrival.isClosed()) {
                return arrival;
            }
            // Another peer may state the same address now, so only a new
            // connection to that address is tried.
            if (!connectWhenConsumerOffline && InteractionStages.isReply(header)) {
                throw consumerLost(header, remoteRootURI);
            }
        } else if (InteractionStages.isReply(header)) {
            final ChainChannel opened = channels.get(remoteRootURI);
            final ChainChannel stated = accepted.get(remoteRootURI);
            if (!isOpen(opened) && isOpen(stated)) {
                return stated;
            }
        }
        return outgoing(header, remoteRootURI);
    }

    /**
     * Returns the open channel that this transport opened to a peer, connecting
     * if there is none.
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
        while (true) {
            final Object lock = connectLocks.computeIfAbsent(remoteRootURI, uri -> new Object());
            synchronized (lock) {
                if (connectLocks.get(remoteRootURI) != lock) {
                    // The thread that held this lock has removed it, and
                    // another thread may be connecting under a new one.
                    continue;
                }
                try {
                    return connect(header, remoteRootURI);
                } finally {
                    connectLocks.remove(remoteRootURI, lock);
                }
            }
        }
    }

    /**
     * Connects to a peer, unless another thread has just done so. Called with
     * the peer's lock held.
     */
    private ChainChannel connect(final MALMessageHeader header, final String remoteRootURI)
            throws MALTransmitErrorException {
        ChainChannel channel = channels.get(remoteRootURI);
        if (channel != null && !channel.isClosed()) {
            return channel;
        }
        if (!connectWhenConsumerOffline && InteractionStages.isReply(header)
                && (channel != null || accepted.containsKey(remoteRootURI)
                || lostPeers.contains(remoteRootURI))) {
            throw consumerLost(header, remoteRootURI);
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
        return channel;
    }

    private static MALTransmitErrorException consumerLost(final MALMessageHeader header,
            final String remoteRootURI) {
        LOGGER.log(Level.FINE, "The connection to the consumer {0} was lost and the "
                + "connectWhenConsumerOffline property prevents establishing a new one",
                remoteRootURI);
        return new MALTransmitErrorException(header, new DestinationUnknownException(null), null);
    }

    /**
     * Registers a channel that a peer opened, on its first received message,
     * by the address that the message states, unless an open one states it
     * already.
     *
     * @param source The channel the message arrived on.
     * @param header The message's header.
     */
    void registerIncoming(final ChainChannel source, final MALMessageHeader header) {
        final String sourceRootURI = addressing.getRootURI(new URI(header.getFrom().getValue()));
        accepted.compute(sourceRootURI, (uri, current) -> isOpen(current) ? current : source);
        source.setRemoteURI(sourceRootURI);
        if (source.isClosed() && accepted.get(sourceRootURI) == source) {
            // The connection closed before its peer was known, so its close did
            // not drop the channel nor report the peer as lost.
            closeConnection(sourceRootURI, source);
        }
    }

    /**
     * Drops the channel to a peer whose connection closed, and reports the
     * peer lost unless another open channel to it exists.
     *
     * @param uriTo The root URI of the peer, or null to take it from the
     * channel.
     * @param channel The channel that closed or failed, or null for the one
     * that this transport opened to the peer.
     */
    void closeConnection(final String uriTo, final ChainChannel channel) {
        final String peer = (uriTo == null && channel != null) ? channel.getRemoteURI() : uriTo;

        if (peer != null) {
            final ChainChannel opened = channels.get(peer);
            final ChainChannel stated = accepted.get(peer);
            final ChainChannel closing = (channel != null) ? channel : opened;
            final boolean registered = closing != null && (closing == opened || closing == stated);
            final boolean connected = (opened != closing && isOpen(opened))
                    || (stated != closing && isOpen(stated));

            if (registered) {
                if (!connected) {
                    // Before the channel is dropped, so that a reply finds one
                    // or the other.
                    rememberLost(peer);
                }
                channels.remove(peer, closing);
                accepted.remove(peer, closing);
                // Closing a chain waits for its writer, which may be stuck on
                // a stalled connection, so close it off this thread.
                ForkJoinPool.commonPool().execute(closing::close);
            }

            if (connected) {
                // Such as an older connection to a peer that has since
                // reconnected: the peer is not lost.
                LOGGER.log(Level.FINE, "Closed one of the connections to {0}", peer);
            } else {
                if (!registered) {
                    LOGGER.log(Level.WARNING,
                            "Could not locate associated data channel to close "
                            + "communications, perhaps it was closed before. URI : {0} ",
                            peer);
                }
                peerLost.accept(peer);
            }
        }

        if (channel != null) {
            channel.close();
        }
    }

    private static boolean isOpen(final ChainChannel channel) {
        return channel != null && !channel.isClosed();
    }

    private void rememberLost(final String remoteRootURI) {
        if (!connectWhenConsumerOffline && remoteRootURI.length() <= MAX_LOST_PEER_LENGTH) {
            lostPeers.add(remoteRootURI);
        }
    }

    /**
     * Closes every channel.
     */
    void closeAll() {
        final List<ChainChannel> all = new ArrayList<>(channels.values());
        all.addAll(accepted.values());
        channels.clear();
        accepted.clear();
        for (final ChainChannel channel : all) {
            channel.close();
        }
    }

    /**
     * @return The number of registered channels.
     */
    int size() {
        return channels.size() + accepted.size();
    }

    /**
     * @return The number of lost peers that are remembered (for tests).
     */
    int lostPeerCount() {
        return lostPeers.size();
    }

    /**
     * @return The number of connection locks (for tests).
     */
    int connectLockCount() {
        return connectLocks.size();
    }

    /**
     * The lost peers, in the order they were last lost; the oldest is removed
     * when there are too many.
     */
    private static final class LostPeers extends LinkedHashMap<String, Boolean> {

        private static final long serialVersionUID = 1L;

        LostPeers() {
            super(16, 0.75f, true);
        }

        @Override
        protected boolean removeEldestEntry(final Map.Entry<String, Boolean> eldest) {
            return size() > MAX_LOST_PEERS;
        }
    }
}

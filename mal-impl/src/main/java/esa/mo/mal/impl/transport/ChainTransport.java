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

import esa.mo.mal.impl.ResolvedErrorBody;
import esa.mo.mal.impl.transport.chain.ChainSettings;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.DeliveryFailedException;
import org.ccsds.moims.mo.mal.DestinationUnknownException;
import org.ccsds.moims.mo.mal.InternalException;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.MALSendOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.broker.MALBrokerBinding;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.QoSLevel;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;
import org.ccsds.moims.mo.mal.transport.MALTransport;

/**
 * The MAL transport: one implementation, assembled from a
 * {@link TransportBinding} that supplies what is specific to a protocol (its
 * URIs, its channels to peers, its encoding of messages).
 *
 * <p>
 * The transport keeps the endpoints, sends messages through the channel it
 * keeps to each peer (opened by the binding on first use, replaced once it
 * closes), and fails a send with the transmit error the MAL expects. Received
 * messages enter through {@link #receive}; the messages of one transaction are
 * dispatched to their endpoint in the order received, different transactions
 * in parallel. A message that cannot be delivered is answered with an error,
 * where its interaction expects one.
 *
 * <p>
 * With reliability on in the binding's chain settings, messages to other
 * transports are acknowledged and retransmitted (see {@link Reliability}).
 */
public final class ChainTransport implements MALTransport, TransportContext {

    /**
     * Whether messages to an endpoint of the same transport are delivered
     * in-process, not through the binding. Optional; defaults to true. If it is
     * false, the broker of a provider cannot tell its provider from a peer that
     * states the address of the provider.
     */
    public static final String INPROC_PROPERTY
            = "org.ccsds.moims.mo.mal.transport.gen.fastInProcessMessages";
    /**
     * Whether debug messages are generated.
     */
    public static final String DEBUG_PROPERTY
            = "org.ccsds.moims.mo.mal.transport.gen.debug";
    /**
     * The timeout in seconds to wait for a message to be written. Optional;
     * defaults to 10. A binding may set its own.
     */
    public static final String DELIVERY_TIMEOUT_PROPERTY
            = "org.ccsds.moims.mo.mal.transport.gen.deliverytimeout";
    /**
     * Whether a consumer that was connected before, and whose connection was
     * lost, is connected to again when a reply or a notification is sent to
     * it. Optional; defaults to true. A provider or a broker may disable it so
     * that it does not try to reach consumers that went away. The messages
     * that start an interaction, such as a request to a provider, always
     * connect.
     */
    public static final String CONNECT_WHEN_CONSUMER_OFFLINE_PROPERTY
            = "org.ccsds.moims.mo.mal.transport.gen.connectwhenconsumeroffline";
    /**
     * The transports' logger.
     */
    public static final Logger LOGGER = Logger.getLogger("org.ccsds.moims.mo.mal.transport.gen");

    private final String protocol;
    private final TransportBinding binding;
    private final Map properties;
    private final TransportAddressing addressing;
    private final boolean inProcessSupport;
    private final long deliveryTimeoutMillis;
    private final EndpointRegistry endpoints = new EndpointRegistry();
    private final ErrorReplyBuilder errorReplies;
    private final StreamFactories streams;
    private final InboundDispatcher inbound;
    private final PeerTable peers;
    private volatile Reliability reliability;

    /**
     * @param protocol The protocol, as named in the transport's URIs.
     * @param binding The protocol's binding.
     * @param properties The transport's properties; may be null.
     * @throws MALException If the transport's encoding cannot be created, or a
     * property has an invalid value.
     */
    public ChainTransport(final String protocol, final TransportBinding binding,
            final Map properties) throws MALException {
        this.protocol = protocol;
        this.binding = binding;
        this.properties = properties;
        this.addressing = new TransportAddressing(protocol, binding.protocolDelimiter(),
                binding.serviceDelimiter(), binding.routingDelimiter(), binding.supportsRouting());
        this.streams = new StreamFactories(protocol, properties);
        LOGGER.log(Level.FINE, "Created element stream: {0}", streams.own().getClass().getName());

        boolean lInProcessSupport = true;
        int lDeliveryTime = 10;
        boolean lConnectWhenConsumerOffline = true;
        if (properties != null) {
            if (properties.containsKey(INPROC_PROPERTY)) {
                lInProcessSupport = Boolean.parseBoolean((String) properties.get(INPROC_PROPERTY));
            }
            if (properties.containsKey(DELIVERY_TIMEOUT_PROPERTY)) {
                lDeliveryTime = Integer.parseInt((String) properties.get(DELIVERY_TIMEOUT_PROPERTY));
            }
            if (properties.containsKey(CONNECT_WHEN_CONSUMER_OFFLINE_PROPERTY)) {
                lConnectWhenConsumerOffline = Boolean.parseBoolean(
                        (String) properties.get(CONNECT_WHEN_CONSUMER_OFFLINE_PROPERTY));
            }
        }
        this.inProcessSupport = lInProcessSupport;
        this.deliveryTimeoutMillis = TimeUnit.SECONDS.toMillis(lDeliveryTime);

        this.errorReplies = new ErrorReplyBuilder(this, endpoints, properties);
        this.inbound = new InboundDispatcher(properties, this::dispatchMessage);
        this.peers = new PeerTable(addressing, lConnectWhenConsumerOffline, binding::connect,
                this::notifyConnectionLost);
    }

    /**
     * Initialises the transport: opens the binding, sets the transport's URI
     * base from the binding's address, and starts receiving.
     *
     * @throws MALException If the binding cannot be opened or started.
     */
    public void init() throws MALException {
        final ChainSettings settings = binding.chainSettings();
        if (settings != null && settings.reliability()) {
            reliability = new Reliability(settings, new ReliableNetwork());
            LOGGER.log(Level.INFO, "Transport {0}: reliability on", protocol);
        }
        binding.open(this);
        addressing.initUriBase(binding.address());
        binding.start();
    }

    /**
     * @return The protocol, as named in the transport's URIs.
     */
    public String getProtocol() {
        return protocol;
    }

    /**
     * @return True if the messages between the endpoints of this transport are
     * delivered without a link (see {@link #INPROC_PROPERTY}).
     */
    public boolean isInProcessSupported() {
        return inProcessSupport;
    }

    /**
     * @return The protocol's binding.
     */
    public TransportBinding getBinding() {
        return binding;
    }

    // ------------------------------------------------------------ endpoints

    @Override
    public MALEndpoint createEndpoint(final String localName, final Map qosProperties,
            final NamedValueList supplements) throws MALException {
        final Map<Object, Object> localProperties = new HashMap<>();
        if (null != this.properties) {
            localProperties.putAll(this.properties);
        }
        if (null != qosProperties) {
            localProperties.putAll(qosProperties);
        }

        final String routingName = binding.localName(localName, localProperties);
        Endpoint endpoint = endpoints.getByRoutingName(routingName);
        if (endpoint == null) {
            LOGGER.log(Level.FINE, "Creating endpoint {0} : {1}",
                    new Object[]{localName, routingName});
            endpoint = new Endpoint(this, localName, routingName,
                    addressing.getUriBase() + routingName, supplements,
                    binding.messageFactory(this, localName, routingName, localProperties));
            endpoints.add(localName, routingName, endpoint);
        }
        return endpoint;
    }

    @Override
    public MALEndpoint getEndpoint(final String localName) throws IllegalArgumentException {
        return endpoints.getByLocalName(localName);
    }

    @Override
    public MALEndpoint getEndpoint(final URI uri) throws IllegalArgumentException {
        return endpoints.getByRoutingName(getRoutingPart(uri.getValue()));
    }

    @Override
    public void deleteEndpoint(final String localName) throws MALException {
        final Endpoint endpoint = endpoints.remove(localName);
        if (null != endpoint) {
            LOGGER.log(Level.INFO, "Deleting endpoint {0}", localName);
            endpoint.close();
        }
    }

    @Override
    public MALBrokerBinding createBroker(final String localName, final Blob authenticationId,
            final QoSLevel[] expectedQos, final UInteger priorityLevelNumber,
            final Map defaultQoSProperties) throws MALException {
        // Brokers are provided by the MAL layer.
        return null;
    }

    @Override
    public MALBrokerBinding createBroker(final MALEndpoint endpoint, final Blob authenticationId,
            final QoSLevel[] qosLevels, final UInteger priorities, final Map properties)
            throws MALException {
        // Brokers are provided by the MAL layer.
        return null;
    }

    @Override
    public boolean isSupportedInteractionType(final InteractionType type) {
        return binding.isSupportedInteractionType(type);
    }

    @Override
    public boolean isSupportedQoSLevel(final QoSLevel qos) {
        return binding.isSupportedQoSLevel(qos);
    }

    @Override
    public void close() throws MALException {
        final Reliability current = reliability;
        if (current != null) {
            current.close();
        }
        endpoints.closeAll();
        try {
            binding.close();
        } finally {
            inbound.shutdown();
            LOGGER.fine("Closing outgoing channels");
            peers.closeAll();
        }
    }

    // -------------------------------------------------------------- context

    @Override
    public Map getProperties() {
        return properties;
    }

    @Override
    public TransportAddressing getAddressing() {
        return addressing;
    }

    @Override
    public String getRoutingPart(final String uriValue) {
        return binding.routingPart(addressing, uriValue);
    }

    @Override
    public MALElementStreamFactory getStreamFactory() {
        return streams.own();
    }

    @Override
    public BodyEncoding getBodyEncoding() {
        return streams.ownEncoding();
    }

    @Override
    public MALElementStreamFactory getStreamFactory(final BodyEncoding encoding)
            throws MALException {
        return streams.forEncoding(encoding);
    }

    @Override
    public MALElementStreamFactory getStreamFactory(final MALMessageHeader header,
            final Object replyHandle, final int encodingId) throws MALException {
        if (streams.ownEncoding() == null) {
            // An encoding without an identifier cannot be named by a sender,
            // so every body is decoded with it.
            return streams.own();
        }
        final BodyEncoding received = BodyEncoding.ofId(encodingId);
        if (received == null) {
            final String text = "Unknown body encoding identifier: " + encodingId;
            returnErrorMessage(null, header, null, replyHandle,
                    MALHelper.BAD_ENCODING_ERROR_NUMBER, text);
            throw new MALException(text);
        }
        return streams.forEncoding(received);
    }

    @Override
    public void receive(final ChainChannel source, final TransportMessage message) {
        if (message == null) {
            return;
        }
        message.setConnection(source);
        final Runnable registration = (source != null) ? () -> {
            if (source.getRemoteURI() == null) {
                peers.registerIncoming(source, message.getHeader());
            }
        } : null;
        final Reliability current = reliability;
        if (current == null) {
            inbound.receive(message, registration);
            return;
        }
        if (registration != null) {
            // Also for a message the reliability layer consumes.
            inbound.run(registration);
        }
        current.receive(message);
    }

    @Override
    public void returnError(final MALMessageHeader header, final Object replyHandle,
            final UInteger errorNumber, final String text) throws MALException {
        returnErrorMessage(endpoints.getByRoutingName(getRoutingPart(header.getTo().getValue())),
                header, null, replyHandle, errorNumber, text);
    }

    @Override
    public void transmitError(final MALMessageHeader header, final UInteger errorNumber,
            final String text) {
        if (reliability == null) {
            tellSender(header, ResolvedErrorBody.errorOf(header, errorNumber, text));
        }
    }

    private void tellSender(final MALMessageHeader header, final MOErrorException error) {
        final Endpoint sender = endpoints.getByRoutingName(
                getRoutingPart(header.getFrom().getValue()));
        if (sender != null) {
            sender.transmitError(header, error);
        }
    }

    @Override
    public void closeConnection(final String remoteRootURI, final ChainChannel channel) {
        peers.closeConnection(remoteRootURI, channel);
    }

    @Override
    public void communicationError(final String remoteRootURI, final ChainChannel channel) {
        LOGGER.log(Level.WARNING, "Communication Error with uri: {0}", remoteRootURI);
        peers.closeConnection(remoteRootURI, channel);
    }

    // ----------------------------------------------------------------- send

    @Override
    public void sendMessage(final TransportMessage msg) throws MALTransmitErrorException {
        final MALMessageHeader header = msg.getHeader();
        if (header.getTo() == null || header.getTo().getValue() == null) {
            throw new MALTransmitErrorException(header,
                    new DestinationUnknownException("URI To field must not be null"), properties);
        }

        // The root URI, (e.g. maltcp://10.0.0.1:61616 )
        final String destinationURI = header.getTo().getValue();
        final String remoteRootURI = addressing.getRootURI(new URI(destinationURI));

        // A message to an endpoint of this transport is delivered in-process,
        // but not the answer to a peer that states a local address as its own.
        final String endpointUriPart = getRoutingPart(destinationURI);
        if (msg.getConnection() == null
                && msg.getReplyHandle() == null
                && isInProcess(remoteRootURI, endpointUriPart)) {
            LOGGER.log(Level.FINE, "Routing msg internally to: {0}", endpointUriPart);
            msg.setInProcess();
            inbound.queue(msg);
            return;
        }

        final Reliability current = reliability;
        if (current != null) {
            current.send(msg);
        } else {
            transmit(msg);
        }
    }

    /**
     * @return True if the messages to an endpoint are delivered without a link.
     */
    private boolean isInProcess(final String rootURI, final String routingName) {
        return inProcessSupport
                && addressing.matchesLocalBase(rootURI)
                && endpoints.containsRoutingName(routingName);
    }

    /**
     * Returns whether a received message can come from a peer that this
     * transport sent a message to before. The address in the header is only what
     * the sender states, but this transport opened the connection to the peer
     * itself.
     *
     * @param message The received message.
     * @param peer The URI that the earlier message was sent to.
     * @return False if the message comes from another peer, or over a
     * connection that its sender opened. True if it comes from that peer, or if
     * the protocol does not tell the connection of a message.
     */
    boolean mayComeFrom(final TransportMessage message, final URI peer) {
        if (message.isInProcess()) {
            return true;
        }
        if (isInProcess(addressing.getRootURI(peer), getRoutingPart(peer.getValue()))) {
            return false;
        }
        final ChainChannel connection = message.getConnection();
        return connection == null
                || addressing.getRootURI(binding.resolve(peer)).equals(connection.getOpenedTo());
    }

    /**
     * Sends a message through the channel to its destination's peer, and
     * waits for it to be written.
     */
    private void transmit(final TransportMessage msg) throws MALTransmitErrorException {
        final MALMessageHeader header = msg.getHeader();
        final String destinationURI = header.getTo().getValue();
        final String remoteRootURI = addressing.getRootURI(new URI(destinationURI));
        try {
            LOGGER.log(Level.FINE, "Sending msg. Target root URI: {0} full URI: {1}",
                    new Object[]{remoteRootURI, destinationURI});

            final String targetURI = addressing.getRootURI(binding.route(msg));
            final ChainChannel channel = peers.channelFor(header, msg.getConnection(), targetURI);
            final AtomicReference<Exception> encodeFailure = new AtomicReference<>();
            CompletableFuture<Void> written;
            try {
                written = channel.send(msg, () -> {
                    try {
                        return binding.encode(remoteRootURI, destinationURI, targetURI, msg);
                    } catch (Exception ex) {
                        encodeFailure.set(ex);
                        throw (ex instanceof MALException) ? (MALException) ex
                                : new MALException("Could not encode the message", ex);
                    }
                });
            } catch (MALException ex) {
                if (encodeFailure.get() != null) {
                    throw encodeFailure.get();
                }
                // Not admitted (the egress stayed full, or the channel is
                // closing). A busy connection is not a broken one, so this
                // fails only the message.
                LOGGER.log(Level.WARNING, "Could not send to " + targetURI, ex);
                written = null;
            }
            if (encodeFailure.get() != null) {
                // Encoded on this thread but failed; a stage behind a sequence
                // gate (such as ordering) reports it only through the outcome.
                throw encodeFailure.get();
            }
            if (written == null || !awaitWritten(written, channel, targetURI)) {
                throw new MALTransmitErrorException(header, new DeliveryFailedException(null), null);
            }
            LOGGER.log(Level.FINE, "Finished sending data to: {0}", remoteRootURI);
        } catch (MALTransmitErrorException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.log(Level.SEVERE, "Interrupted while waiting for data reply", e);
            throw new MALTransmitErrorException(header, new InternalException(null), null);
        } catch (Exception t) {
            LOGGER.log(Level.SEVERE, "Could not send message!", t);
            throw new MALTransmitErrorException(header, new InternalException(null), null);
        }
    }

    /**
     * Waits for a message's frame to be written, for at most the result
     * timeout. A write that failed on a connection that is still open is
     * reported as a communication error, so that the channel is replaced.
     *
     * @return True if the frame was written in time.
     */
    private boolean awaitWritten(final CompletableFuture<Void> written,
            final ChainChannel channel, final String targetURI) throws InterruptedException {
        written.whenComplete((ok, failure) -> {
            if (failure != null) {
                LOGGER.log(Level.WARNING, "Could not write to " + targetURI, failure);
                if (!channel.isClosed()) {
                    ForkJoinPool.commonPool().execute(() -> communicationError(targetURI, channel));
                }
            }
        });
        final long timeout = binding.resultTimeoutMillis(deliveryTimeoutMillis);
        try {
            if (timeout > 0) {
                written.get(timeout, TimeUnit.MILLISECONDS);
            } else {
                written.get();
            }
            return true;
        } catch (ExecutionException ex) {
            return false;
        } catch (TimeoutException ex) {
            LOGGER.log(Level.WARNING, "No write result from {0} within {1} ms",
                    new Object[]{targetURI, timeout});
            return false;
        }
    }

    // ------------------------------------------------------------- dispatch

    /**
     * Dispatches a received message to its endpoint, answering it with an
     * error if it cannot be delivered.
     */
    private void dispatchMessage(final TransportMessage msg) {
        // Held outside the try so that, if the delivery below throws, the error
        // can be returned from the endpoint the message was destined for.
        Endpoint endpoint = null;
        try {
            LOGGER.log(Level.FINE, "Processing message : {0}", msg.getHeader().getTransactionId());
            final String endpointUriPart = getRoutingPart(msg.getHeader().getTo().getValue());
            endpoint = endpoints.getByRoutingName(endpointUriPart);
            if (endpoint != null) {
                LOGGER.log(Level.FINE, "Passing message to endpoint {0}", endpoint.getLocalName());
                endpoint.receiveMessage(msg);
            } else {
                LOGGER.log(Level.WARNING, "Endpoint not found: {0}! Double check the "
                        + "uri, in particular, the ending part! Usually happens when there "
                        + "are previous PUBSUB connections from a previously closed application.",
                        endpointUriPart);
                returnErrorMessage(null, msg.getHeader(), msg.getConnection(), msg.getReplyHandle(),
                        MALHelper.DESTINATION_UNKNOWN_ERROR_NUMBER, "Endpoint not found: " + endpointUriPart);
            }
        } catch (Exception | Error e) {
            LOGGER.log((e instanceof Error) ? Level.SEVERE : Level.WARNING,
                    "Error occurred when processing a received message", e);
            final StringWriter wrt = new StringWriter();
            e.printStackTrace(new PrintWriter(wrt));
            try {
                returnErrorMessage(endpoint, msg.getHeader(), msg.getConnection(), msg.getReplyHandle(),
                        MALHelper.INTERNAL_ERROR_NUMBER,
                        "Error occurred: " + e.toString() + " : " + wrt.toString());
            } catch (MALException ex) {
                LOGGER.log(Level.SEVERE, "Error occurred while trying to return error msg!", ex);
            }
        }
    }

    /**
     * Tells the endpoints that a remote peer is gone, so that the MAL can
     * release the state it holds for it, such as the subscriptions a broker is
     * still holding on behalf of a consumer that disconnected.
     */
    private void notifyConnectionLost(final String remoteRootURI) {
        // The endpoints of the peer all start with its root URI followed by the
        // service delimiter. Comparing against the delimiter too keeps a peer
        // on port 1025 from matching one on port 10250.
        final String prefix = remoteRootURI + addressing.getServiceDelim();
        for (final Endpoint endpoint : endpoints.all()) {
            try {
                endpoint.connectionLost(prefix);
            } catch (RuntimeException | Error ex) {
                LOGGER.log(Level.WARNING,
                        "Error informing the endpoint that a connection was lost", ex);
            }
        }
    }

    private void returnErrorMessage(final Endpoint endpoint, final MALMessageHeader srcHdr,
            final ChainChannel connection, final Object replyHandle, final UInteger errorNumber,
            final String errorMsg) throws MALException {
        errorReplies.returnError(endpoint, srcHdr, connection, replyHandle, errorNumber, errorMsg);
    }

    /**
     * @return The number of registered channels (for diagnostics
     * and tests).
     */
    int channelCount() {
        return peers.size();
    }

    /**
     * @return The reliability layer, or null if reliability is off (for
     * diagnostics and tests).
     */
    Reliability reliability() {
        return reliability;
    }

    /**
     * The transport as the reliability layer uses it.
     */
    private final class ReliableNetwork implements Reliability.Network {

        @Override
        public void transmit(final TransportMessage message) throws MALTransmitErrorException {
            ChainTransport.this.transmit(message);
        }

        @Override
        public TransportMessage acknowledgement(final MALMessageHeader received,
                final NamedValueList supplements) throws MALException {
            Endpoint sender = endpoints.getByRoutingName(
                    getRoutingPart(received.getTo().getValue()));
            if (sender == null) {
                sender = endpoints.any();
            }
            if (sender == null) {
                return null;
            }
            return (TransportMessage) sender.createMessage(new Blob(new byte[0]),
                    new URI(received.getFrom().getValue()), Time.now(), InteractionType.SEND,
                    MALSendOperation.SEND_STAGE, received.getTransactionId(),
                    received.getServiceArea(), received.getService(), received.getOperation(),
                    received.getAreaVersion(), false, supplements, properties);
        }

        @Override
        public void deliver(final TransportMessage message) {
            inbound.receive(message, null);
        }

        @Override
        public void failed(final TransportMessage message, final int attempts) {
            final MALMessageHeader header = message.getHeader();
            LOGGER.log(Level.WARNING, "No acknowledgement from {0} after {1} attempts;"
                    + " the message (transaction {2}) is reported as not delivered",
                    new Object[]{header.getTo(), attempts, header.getTransactionId()});
            tellSender(header, new DeliveryFailedException(
                    "No acknowledgement after " + attempts + " attempts"));
        }
    }
}

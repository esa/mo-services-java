/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Generic Transport Framework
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

import esa.mo.mal.impl.transport.util.TransportThreadFactory;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;
import org.ccsds.moims.mo.mal.transport.MALTransport;

/**
 * The MAL-facing side of a transport whose connections are transport chains:
 * endpoints, addressing, the channel to each peer, dispatch of received
 * messages, and the error replies to messages that cannot be delivered.
 *
 * <p>
 * A concrete transport supplies the shape of its URIs, its own encoding and
 * decoding of messages, and a {@link ChainChannel} to a peer (its chain over
 * its link driver). Outgoing messages are encoded by the chain, after the
 * stages that work on messages (such as ordering); a send returns once the
 * message's frame is written, or fails with a transmit error.
 *
 * <p>
 * Received messages are handed to {@link #receive}, which registers a duplex
 * channel for replies to its peer and queues the message for dispatch.
 * Messages of one transaction are dispatched in the order received; different
 * transactions are dispatched in parallel.
 */
public abstract class Transport implements MALTransport, TransportContext {

    /**
     * System property to control whether in-process processing supported.
     */
    public static final String INPROC_PROPERTY
            = "org.ccsds.moims.mo.mal.transport.gen.fastInProcessMessages";
    /**
     * System property to control whether debug messages are generated.
     */
    public static final String DEBUG_PROPERTY
            = "org.ccsds.moims.mo.mal.transport.gen.debug";
    /**
     * The timeout in seconds to wait for confirmation of delivery.
     */
    public static final String DELIVERY_TIMEOUT_PROPERTY
            = "org.ccsds.moims.mo.mal.transport.gen.deliverytimeout";
    /**
     * Whether a peer that was connected before, and whose connection was lost,
     * is connected to again when a message is sent to it (default true). A
     * broker may disable it so that it does not try to reach consumers that
     * went away.
     */
    public static final String CONNECT_WHEN_CONSUMER_OFFLINE_PROPERTY
            = "org.ccsds.moims.mo.mal.transport.gen.connectwhenconsumeroffline";
    /**
     * Charset used for converting the encoded message into a string for
     * debugging.
     */
    public static final Charset UTF8_CHARSET = Charset.forName("UTF-8");
    /**
     * Logger
     */
    public static final java.util.logging.Logger LOGGER = Logger.getLogger(
            "org.ccsds.moims.mo.mal.transport.gen");
    /**
     * Used to create random local names for endpoints.
     */
    protected static final Random RANDOM_NAME = new Random();
    /**
     * The shape of the URIs used by this transport, and the parsing of them.
     */
    protected final TransportAddressing addressing;
    /**
     * True if calls to ourselves should be handled in-process i.e. not via the
     * underlying transport.
     */
    protected final boolean inProcessSupport;
    /**
     * The timeout in seconds to wait for confirmation of delivery.
     */
    protected final int deliveryTimeout;
    /**
     * The endpoints created by this transport, indexed by MAL local name and by
     * transport routing name.
     */
    protected final EndpointRegistry endpoints = new EndpointRegistry();
    /**
     * Builds and sends the error messages that answer messages which could not
     * be delivered or processed.
     */
    protected final ErrorReplyBuilder errorReplies;
    /**
     * Map of QoS properties.
     */
    protected final Map qosProperties;
    /**
     * The thread that registers received messages and queues them for
     * dispatch, in the order they were received.
     */
    private final ExecutorService decoderExecutor;
    /**
     * The thread pool that dispatches received messages to their endpoints.
     */
    private final ExecutorService dispatcherExecutor;
    /**
     * The map of message queues, segregated by transaction id.
     */
    private final Map<Long, IncomingMessageDispatcher> transactionQueues = new HashMap<>();
    /**
     * The channel to each peer, by the peer's root URI.
     */
    private final Map<String, ChainChannel> channels = new ConcurrentHashMap<>();
    /**
     * One lock per peer root URI, held while connecting to it, so that one
     * slow connection does not hold up sending to other peers.
     */
    private final Map<String, Object> connectLocks = new ConcurrentHashMap<>();
    /**
     * The peers this transport has tried to connect to.
     */
    private final Set<String> connectionAttempts = ConcurrentHashMap.newKeySet();
    /**
     * Whether a lost peer is connected to again; see
     * {@link #CONNECT_WHEN_CONSUMER_OFFLINE_PROPERTY}.
     */
    private final boolean connectWhenConsumerOffline;
    /**
     * The stream factory used for encoding and decoding messages.
     */
    private final MALElementStreamFactory streamFactory;
    /**
     * The encoding of the stream factory, or null if it has no identifier.
     */
    private final BodyEncoding bodyEncoding;
    /**
     * The stream factories for decoding bodies received in another encoding,
     * created when first needed.
     */
    private final Map<BodyEncoding, MALElementStreamFactory> decoders = new ConcurrentHashMap<>();

    /**
     * Constructor.
     *
     * @param protocol The protocol string.
     * @param serviceDelim The delimiter to use for separating the URL
     * @param supportsRouting True if routing is supported by the naming
     * convention
     * @param properties The QoS properties.
     * @throws MALException On error.
     */
    public Transport(final String protocol,
            final char serviceDelim,
            final boolean supportsRouting,
            final java.util.Map properties) throws MALException {
        this(protocol, "://", serviceDelim, '@', supportsRouting, properties);
    }

    /**
     * Constructor.
     *
     * @param protocol The protocol string.
     * @param protocolDelim The delimiter to use for separating the protocol
     * part in the URL
     * @param serviceDelim The delimiter to use for separating the URL
     * @param routingDelim The delimiter to use for separating the URL for
     * routing
     * @param supportsRouting True if routing is supported by the naming
     * convention
     * @param properties The QoS properties.
     * @throws MALException On error.
     */
    public Transport(final String protocol,
            final String protocolDelim,
            final char serviceDelim,
            final char routingDelim,
            final boolean supportsRouting,
            final java.util.Map properties) throws MALException {
        this.addressing = new TransportAddressing(protocol, protocolDelim,
                serviceDelim, routingDelim, supportsRouting);
        this.qosProperties = properties;
        this.errorReplies = new ErrorReplyBuilder(this, endpoints, properties);

        streamFactory = MALElementStreamFactory.newFactory(protocol, properties);
        bodyEncoding = BodyEncoding.of(streamFactory);
        LOGGER.log(Level.FINE, "Created element stream: {0}",
                streamFactory.getClass().getName());

        // default values
        boolean lInProcessSupport = true;
        int lDeliveryTime = 10;
        boolean lConnectWhenConsumerOffline = true;

        // decode configuration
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
        this.deliveryTimeout = lDeliveryTime;
        this.connectWhenConsumerOffline = lConnectWhenConsumerOffline;

        TransportThreadFactory decFactory = new TransportThreadFactory("Transport_Decoder");
        this.decoderExecutor = Executors.newSingleThreadExecutor(decFactory);
        this.dispatcherExecutor = TransportThreadFactory.createDispatcherExecutor(properties);
    }

    /**
     * Initialises this transport.
     *
     * @throws MALException On error
     */
    public void init() throws MALException {
        addressing.initUriBase(createTransportAddress());
    }

    @Override
    public MALEndpoint createEndpoint(final String localName, final Map qosProperties,
            final NamedValueList supplements) throws MALException {
        final Map<Object, Object> localProperties = new HashMap<>();

        if (null != this.qosProperties) {
            localProperties.putAll(this.qosProperties);
        }
        if (null != qosProperties) {
            localProperties.putAll(qosProperties);
        }

        final String strRoutingName = getLocalName(localName, localProperties);
        Endpoint endpoint = endpoints.getByRoutingName(strRoutingName);

        if (endpoint == null) {
            LOGGER.log(Level.FINE, "Creating endpoint {0} : {1}",
                    new Object[]{localName, strRoutingName});
            endpoint = internalCreateEndpoint(localName, strRoutingName, localProperties, supplements);
            endpoints.add(localName, strRoutingName, endpoint);
        }

        return endpoint;
    }

    @Override
    public MALEndpoint getEndpoint(final String localName) throws IllegalArgumentException {
        return endpoints.getByLocalName(localName);
    }

    @Override
    public MALEndpoint getEndpoint(final URI uri) throws IllegalArgumentException {
        String endpointUriPart = getRoutingPart(uri.getValue());
        return endpoints.getByRoutingName(endpointUriPart);
    }

    /**
     * Returns the stream factory.
     *
     * @return the stream factory
     */
    @Override
    public MALElementStreamFactory getStreamFactory() {
        return streamFactory;
    }

    @Override
    public Map getProperties() {
        return qosProperties;
    }

    @Override
    public TransportAddressing getAddressing() {
        return addressing;
    }

    /**
     * Returns the encoding of outgoing message bodies.
     *
     * @return the encoding, or null if the stream factory has no identifier.
     */
    public BodyEncoding getBodyEncoding() {
        return bodyEncoding;
    }

    /**
     * Returns the stream factory for a body in the given encoding.
     *
     * @param encoding The encoding.
     * @return the stream factory of this transport if it produces that
     * encoding, otherwise a factory of the encoding's own class.
     * @throws MALException if the factory cannot be created.
     */
    public MALElementStreamFactory getStreamFactory(final BodyEncoding encoding) throws MALException {
        if (encoding == bodyEncoding) {
            return streamFactory;
        }
        MALElementStreamFactory factory = decoders.get(encoding);
        if (factory == null) {
            factory = MALElementStreamFactory.newFactoryForClass(
                    encoding.getFactoryClassName(), qosProperties);
            MALElementStreamFactory existing = decoders.putIfAbsent(encoding, factory);
            if (existing != null) {
                factory = existing;
            }
        }
        return factory;
    }

    /**
     * Returns the stream factory for decoding a received body, selected by the
     * encoding identifier of its header. A transport whose own encoding has no
     * identifier cannot be sent an identifier that names it, so it decodes
     * every body with its own stream factory.
     *
     * @param header The header of the received message.
     * @param encodingId The encoding identifier carried by the header.
     * @return the stream factory for the body.
     * @throws MALException if the identifier names no known encoding, after a
     * BAD_ENCODING error has been returned to the sender.
     */
    @Override
    public MALElementStreamFactory getStreamFactory(final MALMessageHeader header,
            final int encodingId) throws MALException {
        if (bodyEncoding == null) {
            return streamFactory;
        }
        BodyEncoding received = BodyEncoding.ofId(encodingId);
        if (received == null) {
            String text = "Unknown body encoding identifier: " + encodingId;
            returnErrorMessage(header, MALHelper.BAD_ENCODING_ERROR_NUMBER, text);
            throw new MALException(text);
        }
        return getStreamFactory(received);
    }

    /**
     * The entry point for received messages, called by the transport's chains
     * once a message is decoded. If the message arrived on a duplex channel
     * that does not yet know its peer, the channel is registered for replies
     * to the message's sender; the message is then queued for dispatch.
     *
     * @param source The duplex channel the message arrived on, or null if
     * replies do not travel back over the channel it arrived on.
     * @param msg The received message; null (a frame that carried no message)
     * is ignored.
     */
    public void receive(final ChainChannel source, final TransportMessage msg) {
        if (msg == null) {
            return;
        }
        decoderExecutor.submit(() -> {
            LOGGER.log(Level.FINE, "Receiving message : {0}",
                    msg.getHeader().getTransactionId());
            if (source != null && source.getRemoteURI() == null) {
                registerIncoming(source, msg.getHeader());
            }
            receiveIncomingMessage(msg);
        });
    }

    /**
     * The main exit point for messages from this transport.
     *
     * @param msg The message to send.
     * @throws MALTransmitErrorException On transmit error.
     */
    public void sendMessage(final TransportMessage msg) throws MALTransmitErrorException {
        MALMessageHeader header = msg.getHeader();

        if (header.getTo() == null || header.getTo().getValue() == null) {
            throw new MALTransmitErrorException(header,
                    new DestinationUnknownException("URI To field must not be null"), qosProperties);
        }

        // get the root URI, (e.g. maltcp://10.0.0.1:61616 )
        final String destinationURI = header.getTo().getValue();
        final String remoteRootURI = addressing.getRootURI(new URI(header.getTo().getValue()));

        // first check if its actually a message to ourselves
        String endpointUriPart = getRoutingPart(destinationURI);

        if (inProcessSupport
                && addressing.matchesLocalBase(remoteRootURI)
                && endpoints.containsRoutingName(endpointUriPart)) {
            LOGGER.log(Level.FINE, "Routing msg internally to: {0}",
                    new Object[]{endpointUriPart});

            // if local then just send internally
            receiveIncomingMessage(msg);
            return;
        }

        try {
            LOGGER.log(Level.FINE,
                    "Sending msg. Target root URI: {0} full URI: {1}",
                    new Object[]{remoteRootURI, destinationURI});

            final String targetURI = addressing.getRootURI(rerouteMessage(msg));
            final ChainChannel channel = outgoingChannel(header, targetURI);
            final AtomicReference<Exception> encodeFailure = new AtomicReference<>();
            CompletableFuture<Void> written;
            try {
                written = channel.send(msg, () -> {
                    try {
                        return encodeMessage(remoteRootURI, destinationURI, targetURI, msg);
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
                // data was not sent succesfully, throw an exception for the
                // higher MAL layers
                throw new MALTransmitErrorException(header,
                        new DeliveryFailedException(null), null);
            }

            LOGGER.log(Level.FINE,
                    "Finished sending data to: {0}", remoteRootURI);
        } catch (MALTransmitErrorException e) {
            // this stops any true MAL exceptoins getting caught by the generic catch all below
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.log(Level.SEVERE, "Interrupted while waiting for data reply", e);
            throw new MALTransmitErrorException(header,
                    new InternalException(null), null);
        } catch (Exception t) {
            LOGGER.log(Level.SEVERE, "Could not send message!", t);
            throw new MALTransmitErrorException(header,
                    new InternalException(null), null);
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
                    ForkJoinPool.commonPool().execute(() -> communicationError(targetURI, null));
                }
            }
        });
        final long timeout = resultTimeoutMillis();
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

    /**
     * @return How long, in milliseconds, a send waits for its frame to be
     * written before it fails with a transmit error (the frame is still
     * written later); zero or negative to wait indefinitely. The default is the
     * delivery timeout.
     */
    protected long resultTimeoutMillis() {
        return TimeUnit.SECONDS.toMillis(deliveryTimeout);
    }

    /**
     * Returns the open channel to a peer, connecting if there is none.
     */
    private ChainChannel outgoingChannel(final MALMessageHeader header,
            final String remoteRootURI) throws MALTransmitErrorException {
        ChainChannel channel = channels.get(remoteRootURI);
        if (channel != null && !channel.isClosed()) {
            return channel;
        }
        synchronized (connectLocks.computeIfAbsent(remoteRootURI, uri -> new Object())) {
            channel = channels.get(remoteRootURI);
            if (channel != null && !channel.isClosed()) {
                return channel;
            }
            final boolean firstTime = connectionAttempts.add(remoteRootURI);
            if (!connectWhenConsumerOffline && !firstTime) {
                LOGGER.log(Level.FINE, "Could not locate an outgoing data channel and "
                        + "the connectWhenConsumerOffline property prevents establishing a new one");
                throw new MALTransmitErrorException(header, new DestinationUnknownException(null), null);
            }
            LOGGER.log(Level.INFO, "Establishing connection to: {0}", remoteRootURI);
            try {
                channel = openChannel(header, remoteRootURI);
            } catch (MALTransmitErrorException e) {
                throw e;
            } catch (MALException e) {
                LOGGER.log(Level.WARNING, "Could not connect to: " + remoteRootURI, e);
                throw new MALTransmitErrorException(header, new DestinationUnknownException(null), null);
            }
            channels.put(remoteRootURI, channel);
            return channel;
        }
    }

    /**
     * Registers a duplex channel, on its first received message, as the channel
     * to the message's sender, unless an open channel to it exists already.
     */
    private void registerIncoming(final ChainChannel source, final MALMessageHeader header) {
        final String sourceRootURI = addressing.getRootURI(new URI(header.getFrom().getValue()));
        source.setRemoteURI(sourceRootURI);
        channels.compute(sourceRootURI, (uri, current)
                -> (current == null || current.isClosed()) ? source : current);
    }

    /**
     * Used to request the transport close a connection with a client. In this
     * case the transport will terminate all communication channels with the
     * destination in order for them to be re-established.
     *
     * @param uriTo The root URI of the peer, or null to take it from the
     * channel.
     * @param channel The channel that closed or failed, or null if not known.
     */
    public void closeConnection(final String uriTo, final ChainChannel channel) {
        String localUriTo = uriTo;
        // remove all associations with this target URI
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
                notifyConnectionLost(localUriTo);
            }
        }

        if (channel != null) {
            channel.close();
        }
    }

    /**
     * Tells the MAL layer that a remote peer is gone, so that it can release
     * the state it holds for it, such as the subscriptions a broker is still
     * holding on behalf of a consumer that disconnected. Without this the loss
     * is only discovered one failed message at a time.
     *
     * @param remoteRootURI The root URI of the peer that was lost.
     */
    protected void notifyConnectionLost(final String remoteRootURI) {
        // The endpoints of the peer all start with its root URI followed by the
        // service delimiter. Comparing against the delimiter too keeps a peer
        // on port 1025 from matching one on port 10250.
        String prefix = remoteRootURI + addressing.getServiceDelim();

        for (Endpoint endpoint : endpoints.all()) {
            try {
                endpoint.connectionLost(prefix);
            } catch (Throwable ex) {
                LOGGER.log(Level.WARNING,
                        "Error informing the endpoint that a connection was lost", ex);
            }
        }
    }

    /**
     * Used to inform the transport about communication problems with clients.
     * In this case the transport will terminate all communication channels with
     * the destination in order for them to be re-established.
     *
     * @param uriTo The root URI of the peer, or null to take it from the
     * channel.
     * @param channel The channel that failed, or null if not known.
     */
    public void communicationError(final String uriTo, final ChainChannel channel) {
        LOGGER.log(Level.WARNING, "Communication Error with uri: {0}", uriTo);
        closeConnection(uriTo, channel);
    }

    @Override
    public void deleteEndpoint(final String localName) throws MALException {
        final Endpoint endpoint = endpoints.remove(localName);

        if (null != endpoint) {
            LOGGER.log(Level.INFO, "Deleting endpoint", localName);
            endpoint.close();
        }
    }

    @Override
    public void close() throws MALException {
        endpoints.closeAll();

        decoderExecutor.shutdown();
        dispatcherExecutor.shutdown();

        LOGGER.fine("Closing outgoing channels");
        for (final ChainChannel channel : channels.values()) {
            channel.close();
        }
        channels.clear();
        LOGGER.fine("Closed outgoing channels");
    }

    /**
     * @return The number of peers with a registered channel (for diagnostics
     * and tests).
     */
    protected int channelCount() {
        return channels.size();
    }

    /**
     * This method receives an incoming message and adds to to the correct queue
     * based on its transaction id.
     *
     * @param malMsg the message
     */
    public void receiveIncomingMessage(final TransportMessage malMsg) {
        Long transactionId = malMsg.getHeader().getTransactionId();
        LOGGER.log(Level.FINE, "Queuing message : {0}", transactionId);

        synchronized (transactionQueues) {
            IncomingMessageDispatcher dispatcher = transactionQueues.get(transactionId);

            if (dispatcher == null) {
                dispatcher = new IncomingMessageDispatcher(this::dispatchMessage, malMsg);
                transactionQueues.put(transactionId, dispatcher);
                dispatcherExecutor.submit(dispatcher);
            } else if (dispatcher.addMessage(malMsg)) {
                // need to resubmit this to the processing threads
                dispatcherExecutor.submit(dispatcher);
            }

            Set<Long> transactionsToRemove = new HashSet<>();
            for (Map.Entry<Long, IncomingMessageDispatcher> entrySet : transactionQueues.entrySet()) {
                Long transId = entrySet.getKey();
                IncomingMessageDispatcher lproc = entrySet.getValue();

                if (lproc.isFinished()) {
                    transactionsToRemove.add(transId);
                }
            }

            for (Long transId : transactionsToRemove) {
                transactionQueues.remove(transId);
            }
        }
    }

    /**
     * This method dispatches an incoming message by routing it to the
     * appropriate endpoint, returning an error if the message cannot be
     * dispatched.
     *
     * @param msg The source message.
     */
    public void dispatchMessage(final TransportMessage msg) {
        // Held outside the try so that, if the delivery below throws, the error
        // can be returned from the endpoint the message was destined for.
        Endpoint endpoint = null;

        try {
            LOGGER.log(Level.FINE, "Processing message : {0}",
                    msg.getHeader().getTransactionId());

            String endpointUriPart = getRoutingPart(msg.getHeader().getTo().getValue());
            endpoint = endpoints.getByRoutingName(endpointUriPart);

            if (endpoint != null) {
                LOGGER.log(Level.FINE, "Passing message to endpoint {0}",
                        endpoint.getLocalName());
                endpoint.receiveMessage(msg);
            } else {
                LOGGER.log(Level.WARNING, "Endpoint not found: {0}! Double check the "
                        + "uri, in particular, the ending part! Usually happens when there "
                        + "are previous PUBSUB connections from a previously closed application.",
                        new Object[]{endpointUriPart});
                returnErrorMessage(msg.getHeader(), MALHelper.DESTINATION_UNKNOWN_ERROR_NUMBER,
                        "Endpoint not found: " + endpointUriPart);
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Error occurred when receiving data!", e);

            final StringWriter wrt = new StringWriter();
            e.printStackTrace(new PrintWriter(wrt));

            try {
                returnErrorMessage(endpoint, msg.getHeader(), MALHelper.INTERNAL_ERROR_NUMBER,
                        "Error occurred: " + e.toString() + " : " + wrt.toString());
            } catch (MALException ex) {
                LOGGER.log(Level.SEVERE,
                        "Error occurred while trying to return error msg!", ex);
            }
        } catch (Error e) {
            // This is bad, Java errors are serious, 
            // so inform the other side if we can
            LOGGER.log(Level.SEVERE,
                    "Error occurred when processing message!", e);

            final StringWriter wrt = new StringWriter();
            e.printStackTrace(new PrintWriter(wrt));

            try {
                returnErrorMessage(endpoint, msg.getHeader(), MALHelper.INTERNAL_ERROR_NUMBER,
                        "Error occurred: " + e.toString() + " : " + wrt.toString());
            } catch (MALException ex) {
                LOGGER.log(Level.SEVERE, "Error occurred when return error data : {0}", ex);
            }
        }
    }

    @Override
    public void returnError(final MALMessageHeader header, final UInteger errorNumber,
            final String text) throws MALException {
        returnErrorMessage(null, header, errorNumber, text);
    }

    /**
     * Creates a return error message based on a received message.
     *
     * @param srcHdr The source header
     * @param errorNumber The error number
     * @param errorMsg The error message.
     * @throws MALException if cannot encode a response message
     */
    protected void returnErrorMessage(final MALMessageHeader srcHdr,
            final UInteger errorNumber, final String errorMsg) throws MALException {
        returnErrorMessage(null, srcHdr, errorNumber, errorMsg);
    }

    /**
     * Creates a return error message based on a received message, sent from the
     * endpoint the received message was being delivered to.
     *
     * @param endpoint The endpoint the message was being delivered to, or null
     * if it is not known.
     * @param srcHdr The source header
     * @param errorNumber The error number
     * @param errorMsg The error message.
     * @throws MALException if cannot encode a response message
     */
    protected void returnErrorMessage(final Endpoint endpoint, final MALMessageHeader srcHdr,
            final UInteger errorNumber, final String errorMsg) throws MALException {
        errorReplies.returnError(endpoint, srcHdr, errorNumber, errorMsg);
    }

    /**
     * Returns the local name or creates a random one if null.
     *
     * @param localName The existing local name string to check.
     * @param properties The QoS properties.
     * @return The local name to use.
     */
    protected String getLocalName(String localName, final java.util.Map properties) {
        if (localName == null || localName.isEmpty()) {
            // This sets the "sign bit" as zero, to avoid having negative numbers:
            return String.valueOf(RANDOM_NAME.nextInt() & Integer.MAX_VALUE);
        }

        return localName;
    }

    /**
     * Returns the routing part of the URI.
     *
     * @param uriValue The URI value
     * @return the routing part of the URI
     */
    public String getRoutingPart(String uriValue) {
        return addressing.getRoutingPart(uriValue);
    }

    /**
     * Overridable internal method for the creation of endpoints.
     *
     * @param localName The local mal name to use.
     * @param routingName The local routing name to use.
     * @param qosProperties the QoS properties.
     * @param supplements The supplements for this endpoint.
     * @return The new endpoint
     * @throws MALException on Error.
     */
    protected Endpoint internalCreateEndpoint(final String localName,
            final String routingName, final Map qosProperties,
            final NamedValueList supplements) throws MALException {
        return new Endpoint(this, localName, routingName,
                addressing.getUriBase() + routingName, supplements);
    }

    /**
     * Returns the URI whose root selects the channel a message is sent over.
     * By default the message's destination.
     *
     * @param message The message to send.
     * @return The URI to route the message to.
     */
    protected URI rerouteMessage(TransportMessage message) {
        return new URI(message.getHeader().getTo().getValue());
    }

    /**
     * Encodes a message into the bytes the transport sends. Called by the
     * chain, once the message is admitted to the egress and has passed the
     * stages above encoding.
     *
     * @param destinationRootURI The destination root URI.
     * @param destinationURI The complete destination URI.
     * @param targetURI The root URI of the peer the message is sent to.
     * @param msg The message to send.
     * @return The encoded message.
     * @throws Exception if an error.
     */
    protected abstract byte[] encodeMessage(
            final String destinationRootURI,
            final String destinationURI,
            final String targetURI,
            final TransportMessage msg) throws Exception;

    /**
     * Creates the part of the URL specific to this transport instance.
     *
     * @return The transport specific address part.
     * @throws MALException On error
     */
    protected abstract String createTransportAddress() throws MALException;

    /**
     * Opens a channel to a peer: the transport's chain over a connection to
     * it.
     *
     * @param msgHeader The header of the message that needs the channel.
     * @param remoteRootURI The root URI of the peer.
     * @return The open channel.
     * @throws MALException If the peer cannot be reached; the send fails with
     * DESTINATION_UNKNOWN.
     * @throws MALTransmitErrorException To fail the send with a specific
     * error.
     */
    protected abstract ChainChannel openChannel(MALMessageHeader msgHeader,
            String remoteRootURI) throws MALException, MALTransmitErrorException;
}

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
package esa.mo.mal.transport.gen;

import esa.mo.mal.transport.gen.receivers.IncomingMessageHolder;
import esa.mo.mal.transport.gen.receivers.IncomingMessageReceiver;
import esa.mo.mal.transport.gen.sending.ChainMessageSender;
import esa.mo.mal.transport.gen.sending.ConcurrentMessageSender;
import esa.mo.mal.transport.gen.sending.MessageSender;
import esa.mo.mal.transport.gen.sending.OutgoingMessageHolder;
import esa.mo.mal.transport.gen.util.TransportThreadFactory;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.Charset;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.*;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.*;
import org.ccsds.moims.mo.mal.transport.*;

/**
 * A generic implementation of the transport interface.
 *
 * @param <I> The type of incoming message
 * @param <O> The type of the outgoing encoded message
 */
public abstract class Transport<I, O> implements MALTransport {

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
     * The thread that receives incoming message from the underlying transport.
     * All incoming raw data packets are processed by this thread.
     */
    private final ExecutorService decoderExecutor;
    /**
     * The thread pool of input message processors. All incoming messages are
     * processed by this thread pool after they have been decoded by the
     * decoderExecutor thread.
     */
    private final ExecutorService dispatcherExecutor;
    /**
     * The map of message queues, segregated by transaction id.
     */
    private final Map<Long, IncomingMessageDispatcher> transactionQueues = new HashMap<>();
    /**
     * Map of outgoing channels. This associates a URI to a transport resource
     * that is able to send messages to this URI.
     */
    private final OutgoingDataChannels outgoingDataChannelsManager;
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

        // decode configuration
        if (properties != null) {
            if (properties.containsKey(INPROC_PROPERTY)) {
                lInProcessSupport = Boolean.parseBoolean((String) properties.get(INPROC_PROPERTY));
            }

            if (properties.containsKey(DELIVERY_TIMEOUT_PROPERTY)) {
                lDeliveryTime = Integer.parseInt((String) properties.get(DELIVERY_TIMEOUT_PROPERTY));
            }
        }

        this.inProcessSupport = lInProcessSupport;
        this.deliveryTimeout = lDeliveryTime;
        this.outgoingDataChannelsManager = new OutgoingDataChannels(this, properties);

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
        final Map localProperties = new HashMap();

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
    public MALElementStreamFactory getStreamFactory() {
        return streamFactory;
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
    protected MALElementStreamFactory getStreamFactory(final MALMessageHeader header,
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

    public abstract GENMessage decodeMessage(I packet) throws MALException;

    /**
     * On reception of an IO stream this method should be called. This is the
     * main reception entry point into the generic transport for stream based
     * transports.
     *
     * @param receptionHandler The reception handler to pass them to.
     * @param msg The message from the incoming connection
     */
    public void receive(ReceptionHandler receptionHandler, IncomingMessageHolder msg) {
        decoderExecutor.submit(new IncomingMessageReceiver(this, receptionHandler, msg));
    }

    /**
     * The main exit point for messages from this transport.
     *
     * @param multiSendHandle A context handle for multi send
     * @param lastForHandle True if that is the last message in a multi send for
     * the handle
     * @param msg The message to send.
     * @throws MALTransmitErrorException On transmit error.
     */
    public void sendMessage(final Object multiSendHandle, final boolean lastForHandle,
            final GENMessage msg) throws MALTransmitErrorException {
        MALMessageHeader header = msg.getHeader();

        if (header.getTo() == null || header.getTo().getValue() == null) {
            throw new MALTransmitErrorException(header,
                    new DestinationUnknownException("URI To field must not be null"), qosProperties);
        }

        // get the root URI, (e.g. maltcp://10.0.0.1:61616 )
        final String destinationURI = header.getTo().getValue();
        final String remoteRootURI = addressing.getRootURI(header.getToURI());

        // first check if its actually a message to ourselves
        String endpointUriPart = getRoutingPart(destinationURI);

        if (inProcessSupport
                && addressing.matchesLocalBase(remoteRootURI)
                && endpoints.containsRoutingName(endpointUriPart)) {
            LOGGER.log(Level.FINE, "Routing msg internally to: {0}",
                    new Object[]{endpointUriPart});

            // if local then just send internally
            receiveIncomingMessage(new IncomingMessageHolder(msg, new PacketToString(null)));
        } else {
            try {
                LOGGER.log(Level.FINE,
                        "Sending msg. Target root URI: {0} full URI: {1}",
                        new Object[]{remoteRootURI, destinationURI});

                // get outgoing channel
                final ConcurrentMessageSender dataSender = manageCommunicationChannel(msg, false, null);

                OutgoingMessageHolder outgoingMessage = null;
                if (dataSender instanceof ChainMessageSender) {
                    // Chain mode: the chain encodes the message, after the
                    // stages that work on it before encoding.
                    outgoingMessage = ((ChainMessageSender) dataSender).sendThroughChain(msg,
                            () -> encodeMessage(remoteRootURI, destinationURI, multiSendHandle,
                                    lastForHandle, dataSender.getTargetURI(), msg));
                }
                if (outgoingMessage == null) {
                    outgoingMessage = encodeMessage(
                            remoteRootURI, destinationURI, multiSendHandle,
                            lastForHandle, dataSender.getTargetURI(), msg);

                    dataSender.sendMessage(outgoingMessage);
                }

                if (!Boolean.TRUE.equals(outgoingMessage.getResult())) {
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
                LOGGER.log(Level.SEVERE, "Interrupted while waiting for data reply", e);
                throw new MALTransmitErrorException(header,
                        new InternalException(null), null);
            } catch (Exception t) {
                LOGGER.log(Level.SEVERE, "Could not send message!", t);
                throw new MALTransmitErrorException(header,
                        new InternalException(null), null);
            }
        }
    }

    /**
     * Used to request the transport close a connection with a client. In this
     * case the transport will terminate all communication channels with the
     * destination in order for them to be re-established.
     *
     * @param uriTo the connection handler that received this message
     * @param receptionHandler The reception handler to pass them to.
     */
    public void closeConnection(final String uriTo, final ReceptionHandler receptionHandler) {
        String localUriTo = uriTo;
        // remove all associations with this target URI
        if ((localUriTo == null) && (receptionHandler != null)) {
            localUriTo = receptionHandler.getRemoteURI();
        }

        if (localUriTo != null) {
            outgoingDataChannelsManager.closeConnection(localUriTo);
            notifyConnectionLost(localUriTo);
        }

        if (receptionHandler != null) {
            receptionHandler.close();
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
     * @param uriTo the connection handler that received this message
     * @param receptionHandler The reception handler to pass them to.
     */
    public void communicationError(String uriTo, ReceptionHandler receptionHandler) {
        LOGGER.log(Level.WARNING, "Communication Error with uri: {0}", uriTo);
        closeConnection(uriTo, receptionHandler);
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

        synchronized (this) {
            outgoingDataChannelsManager.closeAll();
        }
    }

    /**
     * This method receives an incoming message and adds to to the correct queue
     * based on its transaction id.
     *
     * @param malMsg the message
     */
    public void receiveIncomingMessage(final IncomingMessageHolder malMsg) {
        Long transactionId = malMsg.getMalMsg().getHeader().getTransactionId();
        LOGGER.log(Level.FINE, "Queuing message : {0} : {1}",
                new Object[]{transactionId, malMsg.getSmsg()});

        synchronized (transactionQueues) {
            IncomingMessageDispatcher dispatcher = transactionQueues.get(transactionId);

            if (dispatcher == null) {
                dispatcher = new IncomingMessageDispatcher(this, malMsg);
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
     * @param smsg The message in a string representation for logging.
     */
    public void dispatchMessage(final GENMessage msg, PacketToString smsg) {
        // Held outside the try so that, if the delivery below throws, the error
        // can be returned from the endpoint the message was destined for.
        Endpoint endpoint = null;

        try {
            LOGGER.log(Level.FINE, "Processing message : {0} : {1}",
                    new Object[]{msg.getHeader().getTransactionId(), smsg});

            String endpointUriPart = getRoutingPart(msg.getHeader().getTo().getValue());
            endpoint = endpoints.getByRoutingName(endpointUriPart);

            if (endpoint != null) {
                LOGGER.log(Level.FINE, "Passing message to endpoint {0} : {1}",
                        new Object[]{endpoint.getLocalName(), smsg});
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
     * This method checks if there is a communication channel for sending a
     * particular message and in addition stores the communication channel on
     * incoming messages in case of bi-directional transports for re-use. If
     * there is no communication channel for sending a message the transport
     * creates and registers it.
     *
     * @param msg The message received or to be sent
     * @param isIncomingMsg the message direction
     * @param receptionHandler the message reception handler, null if the
     * message is an outgoing message
     * @return returns an existing or newly created message sender
     * @throws MALTransmitErrorException in case of communication problems
     */
    public synchronized ConcurrentMessageSender manageCommunicationChannel(GENMessage msg,
            boolean isIncomingMsg, ReceptionHandler receptionHandler) throws MALTransmitErrorException {
        ConcurrentMessageSender sender = null;

        if (isIncomingMsg) {
            // incoming msg
            if ((receptionHandler != null) && (receptionHandler.getRemoteURI() == null)) {
                // transport supports bi-directional communication
                // this is the first message received form this reception handler
                // add the remote base URI it is receiving messages from
                URI sourceURI = msg.getHeader().getFromURI();
                String sourceRootURI = addressing.getRootURI(sourceURI);
                receptionHandler.setRemoteURI(sourceRootURI);

                //register the communication channel with this URI if needed
                sender = outgoingDataChannelsManager.registerMessageSender(receptionHandler.getMessageSender(), sourceRootURI);
            }
        } else {
            // outgoing message
            // get target URI
            URI reroutedMsg = this.rerouteMessage(msg);
            String remoteRootURI = addressing.getRootURI(reroutedMsg);
            sender = outgoingDataChannelsManager.manageCommunicationChannelOutgoing(msg.getHeader(), remoteRootURI);
        }

        return sender;
    }

    /**
     * Creates the sender that manages the outgoing channel to one remote root
     * URI. The default queues messages for this transport's sender threads; a
     * transport may return a subclass that sends differently (for example over
     * a transport chain).
     *
     * @param remoteRootURI The root URI of the remote peer.
     * @return A new, empty channel sender, to which the processors (message
     * senders) of the channel are then added.
     */
    protected ConcurrentMessageSender createConcurrentMessageSender(final String remoteRootURI) {
        return new ConcurrentMessageSender(this, remoteRootURI);
    }

    protected URI rerouteMessage(GENMessage message) {
        return message.getHeader().getToURI();
    }

    /**
     * Internal method for encoding the message.
     *
     * @param destinationRootURI The destination root URI.
     * @param destinationURI The complete destination URI.
     * @param multiSendHandle Handle for multi send messages.
     * @param lastForHandle true if last message in a multi send.
     * @param targetURI The target URI.
     * @param msg The message to send.
     * @return The message holder for the outgoing message.
     * @throws Exception if an error.
     */
    protected abstract OutgoingMessageHolder<O> encodeMessage(
            final String destinationRootURI,
            final String destinationURI,
            final Object multiSendHandle,
            final boolean lastForHandle,
            final String targetURI,
            final GENMessage msg) throws Exception;

    /**
     * Creates the part of the URL specific to this transport instance.
     *
     * @return The transport specific address part.
     * @throws MALException On error
     */
    protected abstract String createTransportAddress() throws MALException;

    /**
     * Method to be implemented by the transport in order to return a message
     * sender capable if sending messages to a target root URI.
     *
     * @param msgHeader The message header.
     * @param remoteRootURI the remote root URI.
     * @return returns a message sender capable of sending messages to the
     * target URI
     * @throws MALException in case of error trying to create the communication
     * channel
     * @throws MALTransmitErrorException in case of error connecting to the
     * target URI
     */
    protected abstract MessageSender createMessageSender(MALMessageHeader msgHeader,
            String remoteRootURI) throws MALException, MALTransmitErrorException;

}

/* ----------------------------------------------------------------------------
 * Copyright (C) 2017      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO ZMTP Transport Framework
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
package esa.mo.mal.transport.zmtp;

import esa.mo.mal.encoder.zmtp.header.ZMTPHeaderDecoder;
import esa.mo.mal.encoder.zmtp.header.ZMTPHeaderStreamFactory;
import esa.mo.mal.impl.transport.ChainChannel;
import esa.mo.mal.impl.transport.MessageFactory;
import esa.mo.mal.impl.transport.PeerChannels;
import esa.mo.mal.impl.transport.TransportBinding;
import esa.mo.mal.impl.transport.TransportContext;
import esa.mo.mal.impl.transport.TransportMessage;
import esa.mo.mal.impl.transport.UnreadableMessageLog;
import esa.mo.mal.impl.transport.body.LazyMessageBody;
import esa.mo.mal.impl.transport.chain.ChainSettings;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.encoding.MALElementInputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.QoSLevel;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.zeromq.ZContext;
import org.zeromq.ZMQ;

/**
 * The binding of the MAL to ZMTP.
 *
 * The following properties configure the transport:
 *
 * org.ccsds.moims.mo.mal.transport.tcpip.wrap
 * org.ccsds.moims.mo.mal.transport.tcpip.debug == debug mode , affects logging
 * org.ccsds.moims.mo.mal.transport.tcpip.numconnections == number of
 * connections to a different MAL (either server / client)
 * org.ccsds.moims.mo.mal.transport.tcpip.inputprocessors == number of threads
 * processing in parallel raw MAL messages
 * org.ccsds.moims.mo.mal.transport.tcpip.host == adapter (host / IP Address)
 * that the transport will use for incoming connections. In case of a pure
 * client (i.e. not offering any services) this property should be omitted.
 * org.ccsds.moims.mo.mal.transport.tcpip.port == port that the transport
 * listens to. In case this is a pure client, this property should be omitted.
 *
 * The general logic is the following : The transport at first initialises the
 * server listen port (if this is a server, offering services).
 *
 * On receiving a request to send a MAL Message the transport tries to find if
 * it has allocated some recourses associated with the target URI (has already
 * the means to exchange data with it) and if not, it opens a channel to the
 * target server: a transport chain over a DEALER socket. Messages are received
 * on one ROUTER socket, and on a SUB socket if multicast is mapped, through one
 * inbound chain (see {@link PeerChannels}).
 *
 * In the case of malformed MAL messages or communication errors, all resources
 * related to the remote URI are released and need to be reestablished.
 *
 * URIs:
 *
 * The ZMTP Transport, generates URIs, in the for of :
 * {@code malzmtp://<host>:<port or client ID>/<service id>} There are two
 * categories of URIs Client URIs, which are in the form of
 * {@code malzmtp://<host>:<clientId>/<serviceId>} , where * the client id is a
 * unique identifier for the client on its host, for example :
 * 4783fbc147ab7aa56e7fff and ServerURIs, which are in the form of
 * {@code malzmtp://<host>:<port>-<serviceId>} and clients can actively connect
 * to.
 *
 * If a MAL instance does not offer any services then all of its endpoints get a
 * Client URI. If a MAL instance offers at least one service then all of its
 * endpoints get a Server URI. A service provider communicates with a service
 * consumer with the communication channel that the service consumer initiated
 * (uses bidirectional TCP/IP communication).
 *
 */
public final class ZMTPBinding implements TransportBinding {

    /**
     * The point-to-point communication pattern.
     */
    public static final int ZMTP_COMMUNICATION_PATTERN_P2P = 1;
    /**
     * The multicast communication pattern.
     */
    public static final int ZMTP_COMMUNICATION_PATTERN_MULTICAST = 2;

    /**
     * This node's MAL URI, {@code malzmtp://host:port}. Optional: without it,
     * the transport binds a free port, the first that ZeroMQ finds from 49152
     * (with multicast on, the next port must then also be free).
     */
    static final String LOCAL_URI_PROPERTY_KEY
            = "org.ccsds.moims.mo.mal.transport.zmtp.localuri";
    static final String MAPPING_DIRECTORY_FILE_KEY
            = "org.ccsds.moims.mo.mal.transport.zmtp.mappingdirectoryfile";
    /**
     * Logger
     */
    public static final java.util.logging.Logger RLOGGER = Logger.getLogger(
            "org.ccsds.moims.mo.mal.transport.zmtp");

    /**
     * The server URI that the channel destination socket is set up on
     */
    private String localURI;

    /**
     * The server port that the channel destination socket is set up on.
     *
     * Extracted from localURI
     */
    private int localPort;

    /**
     * True if no local URI is set: the transport binds a free port.
     */
    private boolean freePort;

    /**
     * Holds ZMQ Context of the binding used to create sockets
     */
    private ZContext zmqContext;

    /**
     * Holds ZMQ URI mapping implementation class instance
     */
    private ZMTPURIMapping uriMapping;

    /**
     * Holds ZMTP String Mapping Directory used for MDK encoding/decoding
     */
    private ZMTPStringMappingDirectory stringMappingDirectory = new ZMTPStringMappingDirectory();

    /**
     * Holds default ZMTP Configuration loaded from properties.
     *
     * Can be overloaded per-message basis
     */
    private ZMTPConfiguration defaultConfiguration;

    /**
     * MCAST server
     */
    private ZMTPChannelDestination multicastDest;

    /**
     * Encoder stream factory used to decode/encode the message header.
     */
    private ZMTPHeaderStreamFactory hdrStreamFactory;

    /**
     * The former switch between transport chains and the socket plumbing they
     * replaced; ignored, as the transport always runs on transport chains.
     */
    public static final String PROPERTY_CHAIN = "org.ccsds.moims.mo.mal.transport.zmtp.chain";
    /**
     * The outgoing frames per priority class and peer before
     * senders of that class wait. Optional; defaults to 32.
     */
    public static final String PROPERTY_EGRESS_CAPACITY
            = "org.ccsds.moims.mo.mal.transport.zmtp.egresscapacity";
    /**
     * The bytes per priority class and peer queued before senders
     * of that class wait (a high-water mark). Optional; defaults to 4194304
     * (4 MiB).
     */
    public static final String PROPERTY_EGRESS_BYTES
            = "org.ccsds.moims.mo.mal.transport.zmtp.egressbytes";
    /**
     * How long, in milliseconds, a send waits for room in its
     * priority class before failing. Zero or negative waits indefinitely.
     * Optional; defaults to 10000.
     */
    public static final String PROPERTY_ADMISSION_TIMEOUT
            = "org.ccsds.moims.mo.mal.transport.zmtp.admissiontimeout";

    /**
     * "true" to stamp each outgoing message of a flow with its
     * order sequence (an orderSeq supplement), so that a receiver can restore
     * each flow's order. Optional; defaults to false, which keeps the bytes on
     * the wire those of the released transport.
     */
    public static final String PROPERTY_ORDERING
            = "org.ccsds.moims.mo.mal.transport.zmtp.ordering";
    private static final String PROPERTY_PREFIX = "org.ccsds.moims.mo.mal.transport.zmtp.";

    private final boolean supportsRouting;
    private final ChainSettings chainSettings;
    private TransportContext context;
    private PeerChannels chainChannels;
    private ZMTPLinkDriver driver;

    /**
     * @param supportsRouting True if the naming convention supports routing.
     * @param properties The transport's properties.
     * @param uriMapping The mapping of MAL URIs to ZMTP addresses.
     * @throws MALException If a setting has an invalid value.
     */
    public ZMTPBinding(final boolean supportsRouting, final java.util.Map properties,
            final ZMTPURIMapping uriMapping) throws MALException {
        this.supportsRouting = supportsRouting;
        // First assume minimal default config
        defaultConfiguration = new ZMTPConfiguration();
        hdrStreamFactory = new ZMTPHeaderStreamFactory(stringMappingDirectory);

        this.uriMapping = uriMapping;
        this.chainSettings = ChainSettings.parse(properties, PROPERTY_PREFIX);
        RLOGGER.info("ZMTP transport using transport chains (" + chainSettings.describe() + ")");

        // decode configuration
        if (properties != null) {
            // Load actual default ZMTP mapping & QoS configuration from properties
            defaultConfiguration = new ZMTPConfiguration(defaultConfiguration, properties);
            if (properties.containsKey(MAPPING_DIRECTORY_FILE_KEY)) {
                String mappingDirPath = (String) properties.get(MAPPING_DIRECTORY_FILE_KEY);
                if (!mappingDirPath.isEmpty()) {
                    stringMappingDirectory.loadDirectory(mappingDirPath);
                }
            }
            if (properties.containsKey(LOCAL_URI_PROPERTY_KEY)) {
                this.localURI = (String) properties.get(LOCAL_URI_PROPERTY_KEY);
                try {
                    URI uri = new URI(this.localURI);
                    if (uri.getPort() == -1) {
                        RLOGGER.log(Level.SEVERE,
                                "Malformed URI (missing port): {0}", localURI);
                    } else {
                        this.localPort = uri.getPort();
                    }
                } catch (URISyntaxException e) {
                    RLOGGER.log(Level.SEVERE, "Invalid URI: {0}", localURI);
                }
            } else {
                useFreePort();
            }
        } else {
            useFreePort();
        }
    }

    /**
     * Without a local URI, the transport binds a free port when it opens (see
     * {@link ZMTPLinkDriver#listenOnFreePort}); its URI is
     * {@code malzmtp://localhost:<port>}.
     */
    private void useFreePort() {
        this.freePort = true;
        this.localPort = 0;
        this.localURI = "malzmtp://localhost:0";
        RLOGGER.log(Level.INFO, "No local URI set: a free port is bound when the transport opens");
    }

    @Override
    public char serviceDelimiter() {
        return '/';
    }

    @Override
    public ChainSettings chainSettings() {
        return chainSettings;
    }

    @Override
    public boolean supportsRouting() {
        return supportsRouting;
    }

    @Override
    public void open(final TransportContext transportContext) throws MALException {
        // The header always names the body encoding, so it needs an identifier
        if (transportContext.getBodyEncoding() == null) {
            throw new MALException("The ZMTP transport requires a body encoding with an identifier, not: "
                    + transportContext.getStreamFactory().getClass().getName());
        }
        this.context = transportContext;
        zmqContext = new ZContext(4);
        // Point-to-point traffic through transport chains over a ZMTP link
        // driver in this transport's context.
        driver = new ZMTPLinkDriver(zmqContext, false, uriMapping, localURI,
                chainSettings.maxMessageBytes());
        chainChannels = new PeerChannels(transportContext, driver, chainSettings,
                this::decodeReceived);
        if (freePort) {
            // The port must be known before the transport's address is, so the
            // receiving socket is bound now; no peer can yet know the address.
            localPort = driver.listenOnFreePort(chainChannels);
            localURI = "malzmtp://localhost:" + localPort;
            RLOGGER.log(Level.INFO, "No local URI set. Bound a free port: {0}", localURI);
        }
    }

    @Override
    public String address() throws MALException {
        // Return channel destination URI
        return getDefaultHost() + ':' + localPort;
    }

    @Override
    public void start() throws MALException {
        if (!freePort) {
            chainChannels.start();
        }
        RLOGGER.log(Level.INFO, "Started ZMTP transport chains at {0} ({1})",
                new Object[]{localURI, uriMapping.getLocalPtpZmtpUri(localURI)});
        startMulticastDestination();
    }

    private void startMulticastDestination() throws MALException {
        String mappedMcastURI = uriMapping.getLocalMcastZmtpUri(localURI);
        if (mappedMcastURI != null) {
            RLOGGER.log(Level.INFO, "Starting ZMTP MCAST Channel Destination at {0} ({1})",
                    new Object[]{localURI, mappedMcastURI});
            try {
                multicastDest = new ZMTPChannelDestination(this,
                        ZMTP_COMMUNICATION_PATTERN_MULTICAST, mappedMcastURI);
                multicastDest.runRxThread();
                RLOGGER.log(Level.INFO,
                        "Started ZMTP MCAST Channel Destination at {0} ({1})",
                        new Object[]{localURI, mappedMcastURI});
            } catch (Exception ex) {
                throw new MALException("Error initialising ZMTP MCAST Channel Destination", ex);
            }
        } else {
            RLOGGER.log(Level.INFO,
                    "No ZMTP MCAST Channel Destination mapped from {0}", localURI);
        }

    }

    @Override
    public boolean isSupportedInteractionType(final InteractionType type) {
        // Supports all IPs
        return true;
    }

    @Override
    public boolean isSupportedQoSLevel(final QoSLevel qos) {
        // The underlying TCP transport only supports BESTEFFORT
        // It has to be kept in mind that ZMQ can use other transports and it is
        // configurable by URI mapping, so this method can be improved

        return qos == QoSLevel.BESTEFFORT;
    }

    @Override
    public void close() throws MALException {
        if (null != chainChannels) {
            chainChannels.close();
            chainChannels = null;
        }
        if (null != multicastDest) {
            multicastDest.interrupt();
        }
        if (null != this.getZmqContext()) {
            // Don't destroy the context properly as it locks the application
            //this.getZmqContext().destroy();
        }
    }

    @Override
    public ChainChannel connect(final MALMessageHeader msgHeader,
            final String remoteRootURI) throws MALException {
        return chainChannels.connect(remoteRootURI);
    }

    /**
     * Decodes a received message for the inbound chain: a message that cannot
     * be decoded is logged and dropped.
     */
    private TransportMessage decodeReceived(final byte[] packet, final Link source) {
        try {
            return decodeMessage(packet);
        } catch (MALException | RuntimeException ex) {
            UnreadableMessageLog.log(null, "its header", ex);
            return null;
        }
    }

    /**
     * Decodes a received message.
     *
     * @param packet The received bytes.
     * @return The message, or null if its body cannot be decoded (an error is
     * then returned to the sender).
     * @throws MALException If the header cannot be decoded.
     */
    public TransportMessage decodeMessage(byte[] packet) throws MALException {
        // Default configuration (loaded from transport properties) is used for decoding
        ZMTPMessageHeader header = new ZMTPMessageHeader(defaultConfiguration);
        final ByteArrayInputStream is = new ByteArrayInputStream(packet);
        ZMTPHeaderDecoder headerDecoder = hdrStreamFactory.getHeaderDecoder(is);
        header.decode(headerDecoder);
        MALElementStreamFactory bodyStreamFactory = context.getStreamFactory(header,
                header.getBodyEncodingId());

        try {
            // Now get the body part for decoding it later
            byte[] remainingData = headerDecoder.getRemainingEncodedData();

            final MALElementInputStream enc = bodyStreamFactory.createInputStream(new ByteArrayInputStream(remainingData));
            LazyMessageBody body = LazyMessageBody.createMessageBody(header, bodyStreamFactory, enc);
            return new ZMTPMessage(hdrStreamFactory, header, body, bodyStreamFactory,
                    context.getProperties());
        } catch (MALException ex) {
            RLOGGER.log(Level.INFO, "Something went wrong!", ex);
            context.returnError(header, MALHelper.INTERNAL_ERROR_NUMBER,
                    "The message body could not be decoded. The message will be discarded!");

            return null;
        }
    }

    @Override
    public byte[] encode(final String destinationRootURI,
            final String destinationURI, final String targetURI,
            final TransportMessage msg) throws Exception {
        final ByteArrayOutputStream lowLevelOutputStream = new ByteArrayOutputStream();
        ((ZMTPMessage) msg).encodeMessage(context.getStreamFactory(), null, lowLevelOutputStream,
                false);
        return lowLevelOutputStream.toByteArray();
    }

    @Override
    public MessageFactory messageFactory(final TransportContext transportContext,
            final String localName, final String routingName, final Map properties) {
        return new ZMTPMessageFactory(hdrStreamFactory,
                new ZMTPConfiguration(defaultConfiguration, properties),
                transportContext.getBodyEncoding().getId());
    }

    /**
     * Provide a default IP address for this host
     *
     * @return The transport specific address part.
     * @throws MALException On error
     */
    private String getDefaultHost() throws MALException {
        try {
            final InetAddress addr = Inet4Address.getLocalHost();
            final StringBuilder hostAddress = new StringBuilder();
            if (addr instanceof Inet6Address) {
                RLOGGER.fine("ZMTP Address class is IPv6");
                hostAddress.append('[');
                hostAddress.append(addr.getHostAddress());
                hostAddress.append(']');
            } else {
                hostAddress.append(addr.getHostAddress());
            }

            return hostAddress.toString();
        } catch (UnknownHostException ex) {
            throw new MALException("Could not determine local host address", ex);
        }
    }

    /**
     * Called by the multicast channel destination for each received frame,
     * which enters the inbound chain.
     *
     * @param remoteIdentity The sender's socket identity (unused).
     * @param data The received bytes.
     */
    public void channelDataReceived(byte[] remoteIdentity, byte[] data) {
        final PeerChannels channels = chainChannels;
        if (channels != null) {
            channels.onFrame(driver.inboundLink(), ByteBuffer.wrap(data));
        }
    }

    /**
     * Implementation of ZMTP binding OPEN primitive
     *
     * @param ctxt context to create the socket from
     * @param communicationPattern if P2P, ROUTER-DEALER sockets are created, if
     * multicast, PUB-SUB sockets are created
     * @param zmtpURI valid ZMTP URI
     * @param asServer if true, the socket binds to the given URI, listening for
     * connections, if false the socket connects to the given URI
     * @return ZMQ Socket instance configured according to the parameters
     */
    public static ZMQ.Socket openSocket(ZContext ctxt, int communicationPattern,
            String zmtpURI, boolean asServer) throws IllegalArgumentException {
        return openSocket(ctxt, communicationPattern, zmtpURI, asServer,
                ChainSettings.DEFAULT_MAX_MESSAGE_BYTES);
    }

    /**
     * As {@link #openSocket(ZContext, int, String, boolean)}, with the bytes of
     * the longest message that a socket opened as a server receives.
     */
    static ZMQ.Socket openSocket(ZContext ctxt, int communicationPattern,
            String zmtpURI, boolean asServer, int maxMessageBytes)
            throws IllegalArgumentException {
        ZMQ.Socket ret = null;
        if (zmtpURI == null) {
            throw new IllegalArgumentException();
        }
        if (asServer) {
            switch (communicationPattern) {
                case ZMTP_COMMUNICATION_PATTERN_P2P:
                    ret = ctxt.createSocket(ZMQ.ROUTER);
                    break;
                case ZMTP_COMMUNICATION_PATTERN_MULTICAST:
                    ret = ctxt.createSocket(ZMQ.SUB);
                    // Subscribe to everything coming to that socket
                    ret.subscribe("".getBytes());
                    break;
                default:
                    throw new IllegalArgumentException();
            }
            ret.setMaxMsgSize(maxMessageBytes);
            ret.bind(zmtpURI);
        } else {
            switch (communicationPattern) {
                case ZMTP_COMMUNICATION_PATTERN_P2P:
                    ret = ctxt.createSocket(ZMQ.DEALER);
                    break;
                case ZMTP_COMMUNICATION_PATTERN_MULTICAST:
                    ret = ctxt.createSocket(ZMQ.PUB);
                    break;
                default:
                    throw new IllegalArgumentException();
            }
            ret.connect(zmtpURI);
        }
        return ret;
    }

    /**
     * Returns the ZMQ context.
     *
     * @return the zmqContext
     */
    public ZContext getZmqContext() {
        return zmqContext;
    }

}

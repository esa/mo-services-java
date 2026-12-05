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
import esa.mo.mal.impl.transport.chain.ChainSettings;
import esa.mo.mal.transport.gen.Endpoint;
import esa.mo.mal.transport.gen.GENMessage;
import esa.mo.mal.transport.gen.PacketToString;
import esa.mo.mal.transport.gen.Transport;
import esa.mo.mal.transport.gen.body.LazyMessageBody;
import esa.mo.mal.transport.gen.receivers.IncomingMessageHolder;
import esa.mo.mal.transport.gen.sending.ChainMessageSender;
import esa.mo.mal.transport.gen.sending.ConcurrentMessageSender;
import esa.mo.mal.transport.gen.sending.MessageSender;
import esa.mo.mal.transport.gen.sending.OutgoingMessageHolder;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.Map;
import java.util.Random;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.broker.MALBrokerBinding;
import org.ccsds.moims.mo.mal.encoding.MALElementInputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.QoSLevel;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.zeromq.ZMQ;
import org.zeromq.ZContext;

/**
 * The ZMTP MAL Transport implementation.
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
 * the means to exchange data with it) and if not, it creates -numconnections-
 * connections to the target server. If a client has already opened a connection
 * to a server the server will re-use that communication channel to send back
 * data to the client.
 *
 * On the server, each incoming connection is handled separately by a different
 * thread which on the first message reception associates the remote URI with
 * the connection (socket). This has the consequence that if the server wants to
 * either use a service, or reply to the remote URI, it will use on of these
 * already allocated communication resources.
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
public class ZMTPTransport extends Transport<byte[], byte[]> {

    public static final int ZMTP_COMMUNICATION_PATTERN_P2P = 1;
    public static final int ZMTP_COMMUNICATION_PATTERN_MULTICAST = 2;

    protected static final String LOCAL_URI_PROPERTY_KEY
            = "org.ccsds.moims.mo.mal.transport.zmtp.localuri";
    protected static final String MAPPING_DIRECTORY_FILE_KEY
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
     * P2P server
     */
    private ZMTPChannelDestination ptpDest;

    /**
     * MCAST server
     */
    private ZMTPChannelDestination multicastDest;

    /**
     * Encoder stream factory used to decode/encode the message header.
     */
    private ZMTPHeaderStreamFactory hdrStreamFactory;

    /**
     * Set to {@code true} to carry point-to-point messages through transport
     * chains (one inbound chain, one outgoing chain per peer) instead of the
     * channel destination and the generic sender threads. The wire format is
     * unchanged. Optional; defaults to false.
     */
    public static final String PROPERTY_CHAIN = "org.ccsds.moims.mo.mal.transport.zmtp.chain";
    /**
     * Chain mode: the outgoing frames per priority class and peer before
     * senders of that class wait. Optional; defaults to 32.
     */
    public static final String PROPERTY_EGRESS_CAPACITY
            = "org.ccsds.moims.mo.mal.transport.zmtp.egresscapacity";
    /**
     * Chain mode: the bytes per priority class and peer queued before senders
     * of that class wait (a high-water mark). Optional; defaults to 4194304
     * (4 MiB).
     */
    public static final String PROPERTY_EGRESS_BYTES
            = "org.ccsds.moims.mo.mal.transport.zmtp.egressbytes";
    /**
     * Chain mode: how long, in milliseconds, a send waits for room in its
     * priority class before failing. Zero or negative waits indefinitely.
     * Optional; defaults to 10000.
     */
    public static final String PROPERTY_ADMISSION_TIMEOUT
            = "org.ccsds.moims.mo.mal.transport.zmtp.admissiontimeout";

    /**
     * Chain mode: "true" to stamp each outgoing message of a flow with its
     * order sequence (an orderSeq supplement), so that a receiver can restore
     * each flow's order. Optional; defaults to false, which keeps the bytes on
     * the wire those of the released transport.
     */
    public static final String PROPERTY_ORDERING
            = "org.ccsds.moims.mo.mal.transport.zmtp.ordering";
    private static final String PROPERTY_PREFIX = "org.ccsds.moims.mo.mal.transport.zmtp.";

    private final ChainSettings chainSettings;
    private ZMTPChainChannels chainChannels;

    /*
   * Constructor.
   *
   * @param protocol The protocol string.
   * @param supportsRouting True if routing is supported by the naming convention
   * @param wrapBodyParts True is body parts should be wrapped in BLOBs
   * @param properties The transport binding properties.
   * @throws MALException On error.
     */
    public ZMTPTransport(final String protocol, final boolean supportsRouting,
            final java.util.Map properties, final ZMTPURIMapping uriMapping) throws MALException {
        super(protocol, '/', supportsRouting, properties);
        // First assume minimal default config
        defaultConfiguration = new ZMTPConfiguration();

        hdrStreamFactory = new ZMTPHeaderStreamFactory(stringMappingDirectory);
        // The header always names the body encoding, so it needs an identifier
        if (getBodyEncoding() == null) {
            throw new MALException("The ZMTP transport requires a body encoding with an identifier, not: "
                    + getStreamFactory().getClass().getName());
        }

        this.uriMapping = uriMapping;
        this.chainSettings = ChainSettings.parse(properties, PROPERTY_PREFIX);
        if (chainSettings.enabled()) {
            RLOGGER.info("ZMTPTransport using chain mode (" + chainSettings.describe() + ")");
        }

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
                // default values - select random port
                this.localPort = getRandomSocketPort();
                this.localURI = "malzmtp://localhost:" + this.localPort;
                RLOGGER.log(Level.INFO,
                        "No local URI set. Generated a random URI: {0}", this.localURI);
            }
        } else {
            // default values - select random port
            this.localPort = getRandomSocketPort();
            this.localURI = "malzmtp://localhost:" + this.localPort;
            RLOGGER.log(Level.INFO,
                    "No local URI set. Generated a random URI: {0}", this.localURI);
        }
    }

    @Override
    public void init() throws MALException {
        super.init();

        zmqContext = new ZContext(4);

        if (chainSettings.enabled()) {
            // Point-to-point traffic through transport chains over a ZMTP link
            // driver in this transport's context, bound where the channel
            // destination would bind.
            final ZMTPLinkDriver driver = new ZMTPLinkDriver(zmqContext, false, uriMapping, localURI);
            chainChannels = new ZMTPChainChannels(this, driver, chainSettings);
            chainChannels.start();
            RLOGGER.log(Level.INFO, "Started ZMTP chain mode at {0} ({1})",
                    new Object[]{localURI, uriMapping.getLocalPtpZmtpUri(localURI)});
        } else {
            startPtpDestination();
        }
        startMulticastDestination();
    }

    private void startPtpDestination() throws MALException {
        String mappedPtpURI = uriMapping.getLocalPtpZmtpUri(localURI);
        RLOGGER.log(Level.INFO,
                "Starting ZMTP PTP Channel Destination at {0} ({1})",
                new Object[]{localURI, mappedPtpURI});
        try {
            ptpDest = new ZMTPChannelDestination(this, ZMTP_COMMUNICATION_PATTERN_P2P, mappedPtpURI);
            ptpDest.runRxThread();
            RLOGGER.log(Level.INFO,
                    "Started ZMTP PTP Channel Destination at {0} ({1})",
                    new Object[]{localURI, mappedPtpURI});
        } catch (Exception ex) {
            throw new MALException("Error initialising ZMTP PTP Channel Destination", ex);
        }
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
    public MALBrokerBinding createBroker(final String localName, final Blob authenticationId,
            final QoSLevel[] expectedQos, final UInteger priorityLevelNumber,
            final Map defaultQoSProperties) throws MALException {
        // not supported by ZMTP transport
        return null;
    }

    @Override
    public MALBrokerBinding createBroker(final MALEndpoint endpoint, final Blob authenticationId,
            final QoSLevel[] qosLevels, final UInteger priorities, final Map properties) throws
            MALException {
        // not supported by ZMTP transport
        return null;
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
        super.close();

        if (null != chainChannels) {
            chainChannels.close();
            chainChannels = null;
        }
        if (null != ptpDest) {
            ptpDest.interrupt();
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
    protected String createTransportAddress() throws MALException {
        // Return channel destination URI
        return getDefaultHost() + ':' + localPort;
    }

    @Override
    protected MessageSender createMessageSender(MALMessageHeader msgHeader,
            String remoteRootURI) throws MALException {
        if (chainChannels != null) {
            return chainChannels.connect(remoteRootURI).sender();
        }
        return createMessageSender(remoteRootURI);
    }

    /**
     * In chain mode the outgoing channel to a peer sends through that peer's
     * chain; otherwise the generic sender is used.
     */
    @Override
    protected ConcurrentMessageSender createConcurrentMessageSender(final String remoteRootURI) {
        return chainSettings.enabled() ? new ChainMessageSender(this, remoteRootURI)
                : super.createConcurrentMessageSender(remoteRootURI);
    }

    /**
     * @return Chain mode: how long a send waits for capacity, in milliseconds;
     * -1 when disabled.
     */
    long admissionTimeoutMillis() {
        return chainSettings.admissionTimeoutMillis();
    }

    public synchronized ZMTPChannelSource createMessageSender(
            String remoteRootURI) throws MALException {
        try {
            String mappedRemoteURI = uriMapping.getRemotePtpZmtpUri(remoteRootURI);
            ZMQ.Socket socket = openSocket(getZmqContext(),
                    ZMTP_COMMUNICATION_PATTERN_P2P, mappedRemoteURI, false);
            return new ZMTPChannelSource(socket);
        } catch (IllegalArgumentException e) {
            RLOGGER.log(Level.WARNING,
                    "Malformed parameters when creating sender to : {0}", remoteRootURI);
            throw new MALException("Malformed parameters when creating sender to : " + remoteRootURI);
        } catch (Exception e) {
            RLOGGER.log(Level.WARNING, "Exception" + e.toString()
                    + " when creating sender to : {0}", remoteRootURI);
            throw new MALException("Exception " + e.toString()
                    + " when creating sender to : " + remoteRootURI);
        }
    }

    @Override
    public GENMessage decodeMessage(byte[] packet) throws MALException {
        // Default configuration (loaded from transport properties) is used for decoding
        ZMTPMessageHeader header = new ZMTPMessageHeader(defaultConfiguration);
        final ByteArrayInputStream is = new ByteArrayInputStream(packet);
        ZMTPHeaderDecoder headerDecoder = hdrStreamFactory.getHeaderDecoder(is);
        header.decode(headerDecoder);
        MALElementStreamFactory bodyStreamFactory = getStreamFactory(header, header.getBodyEncodingId());

        try {
            // Now get the body part for decoding it later
            byte[] remainingData = headerDecoder.getRemainingEncodedData();

            final MALElementInputStream enc = bodyStreamFactory.createInputStream(new ByteArrayInputStream(remainingData));
            LazyMessageBody body = LazyMessageBody.createMessageBody(header, bodyStreamFactory, enc);
            return new ZMTPMessage(hdrStreamFactory, header, body, bodyStreamFactory, qosProperties);
        } catch (MALException ex) {
            RLOGGER.log(Level.INFO, "Something went wrong!", ex);
            returnErrorMessage(header, MALHelper.INTERNAL_ERROR_NUMBER,
                    "The message body could not be decoded. The message will be discarded!");

            return null;
        }
    }

    @Override
    protected OutgoingMessageHolder<byte[]> encodeMessage(
            String destinationRootURI,
            String destinationURI,
            Object multiSendHandle,
            boolean lastForHandle,
            String targetURI,
            GENMessage msg) throws Exception {
        final ByteArrayOutputStream lowLevelOutputStream = new ByteArrayOutputStream();
        ((ZMTPMessage) msg).encodeMessage(getStreamFactory(), null, lowLevelOutputStream, false);
        byte[] data = lowLevelOutputStream.toByteArray();

        return new OutgoingMessageHolder<byte[]>(10,
                destinationRootURI,
                destinationURI,
                multiSendHandle,
                lastForHandle,
                msg,
                data);
    }

    protected ZMTPHeaderStreamFactory getHeaderStreamFactory() {
        return hdrStreamFactory;
    }

    @Override
    protected Endpoint internalCreateEndpoint(final String localName,
            final String routingName, final Map properties, NamedValueList supplements) throws MALException {
        return new ZMTPEndpoint(this, defaultConfiguration, localName,
                routingName, addressing.getUriBase() + routingName, supplements, properties);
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

    public void channelDataReceived(byte[] remoteIdentity, byte[] data) {
        try {
            PacketToString smsg = new PacketToString(data);
            GENMessage malMsg = this.decodeMessage(data);
            this.receive(null, new IncomingMessageHolder(malMsg, smsg));
        } catch (MALException ex) {
            Logger.getLogger(ZMTPTransport.class.getName()).log(Level.SEVERE, null, ex);
        }
    }

    /**
     * This method returns a random port number to be used for differentiating
     * different MAL instances in the same host.
     *
     * @return the random, host unique port number
     */
    private int getRandomSocketPort() {
        // By default the server ports will start on the 1024 range, So we can
        // exclude the first 1000 range from being hit by nasty randomness
        int min = 2024;
        int max = 65536;
        return new Random().nextInt(max - min) + min;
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
        ZMQ.Socket ret = null;
        if (zmtpURI == null) {
            throw new IllegalArgumentException();
        }
        if (asServer) {
            switch (communicationPattern) {
                case ZMTPTransport.ZMTP_COMMUNICATION_PATTERN_P2P:
                    ret = ctxt.createSocket(ZMQ.ROUTER);
                    break;
                case ZMTPTransport.ZMTP_COMMUNICATION_PATTERN_MULTICAST:
                    ret = ctxt.createSocket(ZMQ.SUB);
                    // Subscribe to everything coming to that socket
                    ret.subscribe("".getBytes());
                    break;
                default:
                    throw new IllegalArgumentException();
            }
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

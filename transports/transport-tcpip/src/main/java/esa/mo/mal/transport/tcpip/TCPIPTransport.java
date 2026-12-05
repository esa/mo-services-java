/* ----------------------------------------------------------------------------
 * Copyright (C) 2014      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO TCP/IP Transport Framework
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
package esa.mo.mal.transport.tcpip;

import esa.mo.mal.encoder.tcpip.TCPIPFixedBinaryDecoder;
import esa.mo.mal.impl.transport.chain.ChainSettings;
import esa.mo.mal.transport.gen.*;
import esa.mo.mal.transport.gen.body.LazyMessageBody;
import esa.mo.mal.transport.gen.sending.OutgoingMessageHolder;
import esa.mo.mal.transport.gen.util.MessagePoller;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.ConsoleHandler;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.broker.MALBrokerBinding;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.QoSLevel;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;
import esa.mo.mal.transport.gen.sending.ChainMessageSender;
import esa.mo.mal.transport.gen.sending.ConcurrentMessageSender;
import esa.mo.mal.transport.gen.sending.MessageSender;
import java.io.ByteArrayInputStream;
import org.ccsds.moims.mo.mal.BadEncodingException;
import org.ccsds.moims.mo.mal.DeliveryFailedException;
import org.ccsds.moims.mo.mal.DestinationTransientException;
import org.ccsds.moims.mo.mal.DestinationUnknownException;
import org.ccsds.moims.mo.mal.encoding.MALElementInputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.NamedValueList;

/**
 * The TCPIP MAL Transport implementation.
 *
 * The following properties configure the transport:
 *
 * org.ccsds.moims.mo.mal.transport.tcpip.debug == debug mode , affects logging
 * org.ccsds.moims.mo.mal.transport.tcpip.host == adapter (host / IP Address)
 * that the transport will use for incoming connections. In case of a pure
 * client (i.e. not offering any services) this property should be omitted.
 * org.ccsds.moims.mo.mal.transport.tcpip.port == port that the transport
 * listens to. In case this is a pure client, this property should be omitted.
 *
 * The general logic is the following: The transport at first initializes the
 * server listen port (if this is a server, offering services). On receiving a
 * request to send a MAL Message the transport tries to find if it has allocated
 * some recourses associated with the target URI (has already the means to
 * exchange data with it) and if not, it creates -numconnections- connections to
 * the target server. If a client has already opened a connection to a server
 * the server will re-use that communication channel to send back data to the
 * client.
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
 * The TCPIP Transport generates URIs in the form of:
 * {@code maltcp://<host>:<port or client ID>/<service id>}
 *
 * If a MAL instance does not offer any services then all of its endpoints get a
 * Client URI. If a MAL instance offers at least one service then all of its
 * endpoints get a Server URI. A service provider communicates with a service
 * consumer with the communication channel that the service consumer initiated
 * (uses bidirectional TCP/IP communication).
 *
 */
public class TCPIPTransport extends Transport<TCPIPPacketInfoHolder, byte[]> {

    /**
     * Logger
     */
    public static final java.util.logging.Logger RLOGGER = Logger.getLogger(
            "org.ccsds.moims.mo.mal.transport.tcpip");

    /**
     * System property to control whether the transport automatically sets the
     * host address and port number.
     */
    private static final String PROPERTY_AUTOHOST = "org.ccsds.moims.mo.mal.transport.tcpip.autohost";

    /**
     * System property to define the host address.
     */
    private static final String PROPERTY_HOST = "org.ccsds.moims.mo.mal.transport.tcpip.host";

    /**
     * System property to define the published ip.
     */
    private static final String PROPERTY_PUBLISHED_HOST
            = "org.ccsds.moims.mo.mal.transport.tcpip.publishedhost";

    /**
     * System property to define the port number.
     */
    private static final String PROPERTY_PORT = "org.ccsds.moims.mo.mal.transport.tcpip.port";

    /**
     * Property enabling the chain mode: the socket plumbing (reader threads,
     * data transceivers, sender threads) is replaced by a transport chain per
     * connection, with a bounded priority egress. The wire is unchanged.
     * "true" to enable; off by default.
     */
    public static final String PROPERTY_CHAIN = "org.ccsds.moims.mo.mal.transport.tcpip.chain";

    /**
     * Chain mode: the outgoing frames per priority class and connection before
     * senders of that class wait. Optional; defaults to 32.
     */
    public static final String PROPERTY_EGRESS_CAPACITY
            = "org.ccsds.moims.mo.mal.transport.tcpip.egresscapacity";

    /**
     * Chain mode: the bytes per priority class and connection queued before
     * senders of that class wait (a high-water mark; a larger message is still
     * sent, alone in its class). Optional; defaults to 4194304 (4 MiB).
     */
    public static final String PROPERTY_EGRESS_BYTES
            = "org.ccsds.moims.mo.mal.transport.tcpip.egressbytes";

    /**
     * Chain mode: how long, in milliseconds, a send waits for capacity on a full
     * connection before failing with a delivery failure; a message refused this
     * way is not sent. Zero or negative disables the limit: the send waits until
     * there is capacity. Defaults to 10000.
     */
    public static final String PROPERTY_ADMISSION_TIMEOUT
            = "org.ccsds.moims.mo.mal.transport.tcpip.admissiontimeout";

    /**
     * Chain mode: "true" to stamp each outgoing message of a flow with its
     * order sequence (an orderSeq supplement), so that a receiver can restore
     * each flow's order. Optional; defaults to false, which keeps the bytes on
     * the wire those of the released transport.
     */
    public static final String PROPERTY_ORDERING
            = "org.ccsds.moims.mo.mal.transport.tcpip.ordering";

    /**
     * How long, in milliseconds, a send waits for its frame to be written
     * before failing with a delivery failure (the frame may still be written
     * later). Zero or negative disables the limit. Defaults to 10000, the value
     * the transport has always used.
     */
    public static final String PROPERTY_RESULT_TIMEOUT
            = "org.ccsds.moims.mo.mal.transport.tcpip.resulttimeout";

    /**
     * Whether to disable Nagle's algorithm (TCP_NODELAY) on every connection:
     * "true" sends each frame at once, which shortens request/reply round trips
     * but sends more, smaller segments and lowers the throughput of many small
     * one-way messages. Defaults to false, the transport's behaviour so far.
     */
    public static final String PROPERTY_TCP_NO_DELAY
            = "org.ccsds.moims.mo.mal.transport.tcpip.tcpnodelay";

    private static final String PROPERTY_PREFIX = "org.ccsds.moims.mo.mal.transport.tcpip.";
    private static final long DEFAULT_RESULT_TIMEOUT_MILLIS = 10000;

    /**
     * Port delimiter
     */
    private static final char PORT_DELIMITER = ':';

    /**
     * The server port that the TCP transport listens for incoming connections
     */
    private int serverPort;

    /**
     * Server host, this can be one of the IP Addresses / hostnames of the host.
     */
    private final String serverHost;

    /**
     * Ip this server is bound to.
     */
    private final String serverBindIp;

    /**
     * The client port that the TCP transport uses as unique identifier for the
     * client on its host
     */
    private final int clientPort;

    /**
     * Client host, this can be one of the IP Addresses / hostnames of the host
     */
    private final String clientHost;

    /**
     * Holds the server connection listener
     */
    private TCPIPServerConnectionListener serverConnectionListener = null;

    private boolean autohost = false;
    private final boolean chainMode;
    private final ChainSettings chainSettings;
    private final long resultTimeoutMillis;
    private final boolean tcpNoDelay;
    private TCPIPChainChannels chainChannels;
    private ServerSocket serverSocket;
    private final Map<String, Integer> clientPorts = new HashMap<>();
    private final TCPIPClientSocketsManager clientSockets = new TCPIPClientSocketsManager();

    /**
     * Holds the list of data poller threads
     */
    private final List<MessagePoller> messagePollerThreadPool = new ArrayList<>();

    private static boolean aliasesLoaded = false;

    /**
     * Maps host aliases to their ip
     */
    private static final Map<String, String> aliasToIp = new ConcurrentHashMap<>();

    /**
     * Constructor. Configures host/port and debug settings.
     *
     * @param protocol The protocol string.
     * @param serviceDelim The delimiter to use for separating the URL
     * @param supportsRouting True if routing is supported by the naming
     * convention
     * @param properties The QoS properties.
     * @throws MALException On error.
     */
    @SuppressWarnings("rawtypes")
    public TCPIPTransport(final String protocol, final char serviceDelim,
            final boolean supportsRouting, final java.util.Map properties) throws MALException {
        super(protocol, serviceDelim, supportsRouting, properties);

        RLOGGER.fine("TCPIPTransport (constructor)");

        this.chainSettings = ChainSettings.parse(properties, PROPERTY_PREFIX);
        this.chainMode = chainSettings.enabled();
        this.resultTimeoutMillis = timeoutProperty(properties, PROPERTY_RESULT_TIMEOUT,
                DEFAULT_RESULT_TIMEOUT_MILLIS);
        this.tcpNoDelay = booleanProperty(properties, PROPERTY_TCP_NO_DELAY, false);
        if (chainMode) {
            RLOGGER.info("TCPIPTransport using chain mode (" + chainSettings.describe()
                    + ", result timeout " + describe(resultTimeoutMillis)
                    + ", TCP_NODELAY " + tcpNoDelay + ")");
        }

        // decode configuration
        if (properties != null) {
            loadHostAliases(properties);

            if (properties.containsKey(PROPERTY_AUTOHOST)) {
                if ("true".equals((String) properties.get(PROPERTY_AUTOHOST))) {
                    // Get the local address...
                    properties.put(PROPERTY_HOST, getDefaultHost());
                    autohost = true;
                }
            }

            // host / ip adress
            if (properties.containsKey(PROPERTY_HOST)) {
                //this is a server
                String hostName = (String) properties.get(PROPERTY_HOST);
                try {
                    this.serverBindIp = InetAddress.getByName(hostName).getHostAddress();
                } catch (UnknownHostException ex) {
                    RLOGGER.log(Level.WARNING, "Cannot convert server hostname "
                            + "from properties file to IP address", ex);
                    throw new MALException("Cannot convert server hostname "
                            + "from properties file to IP address", ex);
                }

                if (properties.containsKey(PROPERTY_PUBLISHED_HOST)) {
                    this.serverHost = (String) properties.get(PROPERTY_PUBLISHED_HOST);
                } else {
                    if (this.serverBindIp.equals("0.0.0.0")) {
                        throw new MALException("Property " + PROPERTY_PUBLISHED_HOST + " needs to be "
                                + "specified when bind ip is set to 0.0.0.0");
                    }
                    this.serverHost = this.serverBindIp;
                }

                this.clientHost = null;
            } else {
                //this is a client
                this.serverBindIp = null;
                this.serverHost = null;
                this.clientHost = getDefaultHost();
            }

            // port
            if (serverBindIp != null) {
                //this is a server
                if (properties.containsKey(PROPERTY_PORT)) {
                    try {
                        this.serverPort = Integer.parseInt((String) properties.get(PROPERTY_PORT));
                        InetAddress serverHostAddr = InetAddress.getByName(serverBindIp);
                        serverSocket = new ServerSocket(this.serverPort, 0, serverHostAddr);
                    } catch (NumberFormatException ex) {
                        RLOGGER.log(Level.WARNING, "Cannot parse server port "
                                + "number from properties file to Integer", ex);
                        throw new MALException("Cannot parse server port "
                                + "number from properties file to Integer", ex);
                    } catch (UnknownHostException ex) {
                        Logger.getLogger(TCPIPTransport.class.getName()).log(
                                Level.SEVERE, "Something went wrong...", ex);
                    } catch (IOException ex) {
                        Logger.getLogger(TCPIPTransport.class.getName()).log(
                                Level.SEVERE, "Something went wrong...", ex);
                    }
                } else {
                    try {
                        //use default port
                        InetAddress serverHostAddr = InetAddress.getByName(serverBindIp);
                        int portNumber = 1024;  // Default it to 1024

                        while (true) {
                            try {
                                serverSocket = new ServerSocket(portNumber, 0, serverHostAddr);
                                break;
                            } catch (Exception ex) {
                                RLOGGER.log(Level.FINE,
                                        "Port {0} already in use...", portNumber);
                                portNumber += 1;
                            }
                        }
                        this.serverPort = portNumber;
                    } catch (UnknownHostException ex) {
                        Logger.getLogger(TCPIPTransport.class.getName()).log(
                                Level.SEVERE, "Something went wrong...", ex);
                    }
                }
                this.clientPort = 0;
            } else {
                //this is a client
                this.serverPort = 0;
                this.clientPort = getRandomClientPort();
            }

            // debug mode
            if (properties.containsKey("org.ccsds.moims.mo.mal.transport.tcpip.debug")) {
                Object level = properties.get("org.ccsds.moims.mo.mal.transport.tcpip.debug");

                if (level != null) {
                    try {
                        ConsoleHandler handler = new ConsoleHandler();
                        Level parsedLevel = Level.parse(level.toString());
                        RLOGGER.setLevel(parsedLevel);
                        handler.setLevel(parsedLevel);
                        RLOGGER.log(Level.INFO, "Setting logger to level {0}", RLOGGER.getLevel());
                        RLOGGER.addHandler(handler);
                    } catch (IllegalArgumentException ex) {
                        RLOGGER.log(Level.WARNING, "The debug level supplied by the parameter"
                                + "org.ccsds.moims.mo.mal.transport.tcpip.debug does not exist!"
                                + "Please provide a java-logging compatible debug level.");
                    }
                }
            }

        } else {
            // default values, this is a client
            this.serverBindIp = null;
            this.serverHost = null;
            this.serverPort = 0;
            this.clientHost = getDefaultHost();
            this.clientPort = getRandomClientPort();
        }
    }

    /**
     * Reads a timeout in milliseconds: a positive value is the limit; zero or
     * negative disables it, returned as -1.
     */
    private static long timeoutProperty(final Map properties, final String name, final long dflt)
            throws MALException {
        final Object value = (properties != null) ? properties.get(name) : null;
        if (value == null) {
            return dflt;
        }
        try {
            final long parsed = Long.parseLong(value.toString().trim());
            return (parsed > 0) ? parsed : -1;
        } catch (NumberFormatException ex) {
            throw new MALException("Property " + name + " is not a number: " + value, ex);
        }
    }

    /**
     * Reads a boolean property: the default when it is not set or blank.
     */
    static boolean booleanProperty(final Map properties, final String name, final boolean dflt)
            throws MALException {
        final Object value = (properties != null) ? properties.get(name) : null;
        if (value == null || value.toString().trim().isEmpty()) {
            return dflt;
        }
        final String text = value.toString().trim();
        if ("true".equalsIgnoreCase(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text)) {
            return false;
        }
        throw new MALException("Property " + name + " must be true or false: " + value);
    }

    /**
     * @return True if Nagle's algorithm is disabled on this transport's
     * connections (see {@link #PROPERTY_TCP_NO_DELAY}).
     */
    boolean tcpNoDelay() {
        return tcpNoDelay;
    }

    private static String describe(final long timeoutMillis) {
        return (timeoutMillis > 0) ? timeoutMillis + " ms" : "disabled";
    }

    private static void loadHostAliases(Map properties) {
        if (aliasesLoaded) {
            return;
        }

        int index = 0;
        while (true) {
            // remoteUri@alias@routedUri
            String ALIAS_PROPERTY_NAME = String.format("org.ccsds.moims.mo.mal.transport.tcpip.hostalias.%d", index);
            index += 1;

            String property = (String) properties.get(ALIAS_PROPERTY_NAME);
            if (property != null && !property.isEmpty()) {
                String[] split = property.split("@");
                String alias = split[0];
                String routedUri = split[1].equals("localhost") ? "127.0.0.1" : split[1];
                aliasToIp.put(alias, routedUri);
            } else {
                break;
            }
        }

        aliasesLoaded = true;
    }

    /**
     * Initialize a server socket, if this is a provider
     *
     * @throws org.ccsds.moims.mo.mal.MALException if the TCP/IP server could
     * not be initialised.
     */
    @Override
    public void init() throws MALException {
        super.init();
        RLOGGER.fine("TCPIPTransport.init()");

        if (chainMode) {
            // One chain per connection over a TCP link driver, accepting on the
            // already-bound server socket if this is a server.
            synchronized (this) {
                chainChannels = new TCPIPChainChannels(this,
                        (serverBindIp != null) ? serverSocket : null, chainSettings);
                chainChannels.start();
            }
            return;
        }

        // Is it a server?
        if (serverBindIp != null) {
            // start server socket on predefined port / interface
            try {
                // create thread that will listen for connections
                synchronized (this) {
                    serverConnectionListener = new TCPIPServerConnectionListener(this, serverSocket);
                    serverConnectionListener.start();
                }
                // RLOGGER.log(Level.INFO, "Started TCP Server Transport on port {0}", serverPort);
            } catch (Exception ex) {
                throw new MALException("Error initialising TCP Server", ex);
            }
        }

    }

    @Override
    public MALBrokerBinding createBroker(final String localName,
            final Blob authenticationId, final QoSLevel[] expectedQos,
            final UInteger priorityLevelNumber, final Map defaultQoSProperties)
            throws MALException {
        RLOGGER.fine("TCPIPTransport.createBroker()");
        // not support by TCPIP transport
        return null;
    }

    @Override
    public MALBrokerBinding createBroker(final MALEndpoint endpoint,
            final Blob authenticationId, final QoSLevel[] qosLevels,
            final UInteger priorities, final Map properties)
            throws MALException {
        RLOGGER.info("TCPIPTransport.createBroker() 2");
        // not support by TCPIP transport
        return null;
    }

    /**
     * The MAL TCPIP binding supports SEND, SUBMIT, REQUEST, INVOKE and
     * PROGRESS. PUBSUB is not supported. A MAL implementation layer has to
     * support PUBSUB itself.
     *
     * @param type The interaction Type.
     * @return true if the provided interaction pattern is supported, false
     * otherwise.
     */
    @Override
    public boolean isSupportedInteractionType(final InteractionType type) {
        return InteractionType.PUBSUB.getValue() != type.getValue();
    }

    /**
     * The MAL TCPIP binding supports all QoS levels.
     *
     * @param qos The qos level.
     * @return true if the provided qos is supported, false otherwise.
     */
    @Override
    public boolean isSupportedQoSLevel(final QoSLevel qos) {
        return true;
    }

    /**
     * Close all pollers and socket connections and then close the transport
     * itself.
     *
     * @throws org.ccsds.moims.mo.mal.MALException if could not be closed.
     */
    @Override
    public void close() throws MALException {
        RLOGGER.info("Closing TCPIPTransport...");

        synchronized (this) {
            if (chainChannels != null) {
                chainChannels.close();
            }
            clientSockets.close();

            for (MessagePoller entry : messagePollerThreadPool) {
                entry.close();
            }

            messagePollerThreadPool.clear();
        }

        super.close();

        synchronized (this) {
            if (null != serverConnectionListener) {
                serverConnectionListener.interrupt();

            }
        }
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
    @Override
    protected OutgoingMessageHolder<byte[]> encodeMessage(
            final String destinationRootURI, final String destinationURI,
            final Object multiSendHandle, final boolean lastForHandle,
            final String targetURI, final GENMessage msg) throws Exception {
        try {
            // try to encode the TCPIP Message
            final ByteArrayOutputStream lowLevelOutputStream = new ByteArrayOutputStream();
            ((TCPIPMessage) msg).encodeMessage(getStreamFactory(), lowLevelOutputStream);
            byte[] data = lowLevelOutputStream.toByteArray();

            // message is encoded!
            LOGGER.log(Level.FINE, "GEN Sending data to {0} : {1}",
                    new Object[]{targetURI, new PacketToString(data)});

            return new OutgoingMessageHolder<byte[]>(resultTimeoutMillis, TimeUnit.MILLISECONDS,
                    destinationRootURI,
                    destinationURI, multiSendHandle, lastForHandle, msg, data);
        } catch (MALException ex) {
            LOGGER.log(Level.SEVERE, "GEN could not encode message!", ex);
            throw new MALTransmitErrorException(msg.getHeader(),
                    new BadEncodingException(null), null);
        }
    }

    /**
     * Create an endpoint. This endpoint has an url assigned, which is made of
     * the base url plus the service identifier.
     */
    @Override
    protected Endpoint internalCreateEndpoint(final String localName,
            final String routingName, final Map properties, NamedValueList supplements) throws MALException {
        RLOGGER.log(Level.FINE, "TCPIPTransport.internalCreateEndpoint() with uri: {0}",
                addressing.getUriBase());
        return new TCPIPEndpoint(this, localName, routingName,
                addressing.getUriBase() + routingName, supplements);
    }

    /**
     * Create a transport address.
     *
     * If this is a pure client, create a new client socket. The local port that
     * is automatically assigned to this socket (the ephemeral socket) will be
     * used as the port number for this client.
     *
     * If this is a provider, the host and port as defined in the configuration
     * file are used.
     *
     * @return the created transport address.
     * @throws org.ccsds.moims.mo.mal.MALException if something went wrong.
     */
    @Override
    protected String createTransportAddress() throws MALException {
        String addr;
        if (serverHost == null) {
            addr = clientHost + PORT_DELIMITER + clientPort;
        } else {
            // this a server (and potentially a client)
            addr = serverHost + PORT_DELIMITER + serverPort;
        }

        RLOGGER.log(Level.INFO, "TCP/IP Transport address: {0}", addr);

        return addr;
    }

    /**
     * Called for received messages.
     *
     * The URI from and URI to parameters for the message header are set
     * according to the address information. Later, during decoding, the full
     * URL is formed from the information in the message header.
     *
     * The raw message data is split up in a packet, describing the header, and
     * a packet for the body. These are each decoded separately; the header is
     * decoded using an implementation that follows the MAL TCPIP Transport
     * Binding specification. The body is decoded using whatever we have
     * selected.
     *
     * @param packetInfo The packet information.
     * @return The decoded TCPIPMessage to be passed upwards.
     * @throws org.ccsds.moims.mo.mal.MALException if the message could not be
     * decoded.
     */
    @Override
    public GENMessage decodeMessage(TCPIPPacketInfoHolder packetInfo) throws MALException {
        String serviceDelimStr = Character.toString(addressing.getServiceDelim());
        String from = packetInfo.getUriFrom().getValue();
        if (!from.endsWith(serviceDelimStr)) {
            from += serviceDelimStr;
        }
        String to = packetInfo.getUriTo().getValue();
        if (!to.endsWith(serviceDelimStr)) {
            to += serviceDelimStr;
        }

        // Use an initial empty header to run the decoding process...
        TCPIPMessageHeader header = new TCPIPMessageHeader(new Identifier(from), new Identifier(to));
        byte[] packetData = packetInfo.getPacketData(); // Complete packet

        try {
            // Header must be always decoded with TCP-IP Fixed Binary
            header = header.decode(new TCPIPFixedBinaryDecoder(packetData, 0));
            int decodedHeaderBytes = header.getDecodedHeaderOffset();
            int bodySize = header.getTotalLength() - decodedHeaderBytes;

            // Copy body to separate packet
            byte[] bodyPacketData = new byte[bodySize];
            System.arraycopy(packetData, decodedHeaderBytes, bodyPacketData, 0, bodySize);

            // Decode the body in the encoding the header names
            MALElementStreamFactory encFactory = getStreamFactory(header, header.getEncodingId());
            final ByteArrayInputStream bais = new ByteArrayInputStream(bodyPacketData);
            final MALElementInputStream enc = encFactory.createInputStream(bais);

            LazyMessageBody lazyBody = LazyMessageBody.createMessageBody(header, encFactory, enc);
            return new TCPIPMessage(header, lazyBody, encFactory, qosProperties);
        } catch (Exception ex) {
            RLOGGER.log(Level.WARNING, "The header is: " + header.toString(), ex);
            throw ex; // Rethrow the exception upwards!
        }
    }

    /**
     * Create a message sender which will send out the message passed to this
     * method. If no socket exists yet on the port defined by the destination
     * port of the message, a new socket will be created and stored in the
     * connection pool.
     *
     * Create also a data reader thread for this socket in order to read
     * messages from it no need to register this as it will automatically
     * terminate when the underlying connection is terminated.
     */
    @Override
    protected MessageSender<byte[]> createMessageSender(MALMessageHeader msgHeader,
            String remoteRootURI) throws MALException, MALTransmitErrorException {
        RLOGGER.fine("TCPIPTransport.createMessageSender()");
        if (chainMode) {
            return createChainMessageSender(msgHeader, remoteRootURI);
        }
        try {
            // create a message sender and receiver for the socket
            Integer localPort = clientPorts.get(remoteRootURI);

            // Assign a different client port per remote location
            if (localPort == null) {
                localPort = this.getRandomClientPort();
                clientPorts.put(remoteRootURI, localPort);
            }

            ConnectionTuple toCt = getConnectionParts(remoteRootURI);
            Socket s = clientSockets.get(localPort);

            try {
                s.connect(new InetSocketAddress(toCt.host, toCt.port));
            } catch (IOException exc) {
                RLOGGER.warning("A problem was detected! Assigning a new consumer port...");

                localPort = this.getRandomClientPort();
                clientPorts.put(remoteRootURI, localPort);
                s = clientSockets.get(localPort);
                s.connect(new InetSocketAddress(toCt.host, toCt.port));
            }

            TCPIPTransportDataTransceiver trans = createDataTransceiver(s);

            MessagePoller messageReceiver = new MessagePoller(this, trans, trans);
            messageReceiver.setRemoteURI(remoteRootURI);
            messageReceiver.start();

            messagePollerThreadPool.add(messageReceiver);

            return trans;
        } catch (NumberFormatException nfe) {
            LOGGER.log(Level.WARNING, "Have no means to communicate with client URI: {0}", remoteRootURI);
            throw new MALException("Have no means to communicate with client URI: " + remoteRootURI);
        } catch (UnknownHostException e) {
            LOGGER.log(Level.WARNING, "TCPIP could not find host: {0}", remoteRootURI);
            LOGGER.log(Level.FINE, "TCPIP could not find host: " + remoteRootURI, e);
            throw new MALTransmitErrorException(msgHeader,
                    new DestinationUnknownException(null), null);
        } catch (java.net.ConnectException e) {
            LOGGER.log(Level.WARNING, "TCPIP could not reach: {0}", remoteRootURI);
            LOGGER.log(Level.FINE, "TCPIP could not reach: " + remoteRootURI, e);
            throw new MALTransmitErrorException(msgHeader,
                    new DestinationTransientException(null), null);
        } catch (IOException e) {
            // there was a communication problem, we need to clean up the
            // objects we created in the meanwhile
            LOGGER.log(Level.WARNING, "TCPIP could not connect to: " + remoteRootURI, e);
            communicationError(remoteRootURI, null);

            // rethrow for higher MAL leyers
            throw new MALTransmitErrorException(msgHeader,
                    new DeliveryFailedException(null), null);
        }
    }

    /**
     * Chain mode: opens (or reuses) the connection to a peer and returns the
     * sender the generic transport registers for it. Connection failures map to
     * the same transmit errors as the socket plumbing.
     */
    private MessageSender<byte[]> createChainMessageSender(final MALMessageHeader msgHeader,
            final String remoteRootURI) throws MALException, MALTransmitErrorException {
        final ConnectionTuple target;
        try {
            target = getConnectionParts(remoteRootURI);
        } catch (NumberFormatException nfe) {
            LOGGER.log(Level.WARNING, "Have no means to communicate with client URI: {0}", remoteRootURI);
            throw new MALException("Have no means to communicate with client URI: " + remoteRootURI);
        }
        try {
            return (MessageSender<byte[]>) chainChannels.connect(remoteRootURI, target.host,
                    target.port).getMessageSender();
        } catch (MALException ex) {
            final Throwable cause = ex.getCause();
            if (cause instanceof UnknownHostException) {
                LOGGER.log(Level.WARNING, "TCPIP could not find host: {0}", remoteRootURI);
                throw new MALTransmitErrorException(msgHeader,
                        new DestinationUnknownException(null), null);
            }
            if (cause instanceof java.net.ConnectException) {
                LOGGER.log(Level.WARNING, "TCPIP could not reach: {0}", remoteRootURI);
                throw new MALTransmitErrorException(msgHeader,
                        new DestinationTransientException(null), null);
            }
            LOGGER.log(Level.WARNING, "TCPIP could not connect to: " + remoteRootURI, ex);
            communicationError(remoteRootURI, null);
            throw new MALTransmitErrorException(msgHeader, new DeliveryFailedException(null), null);
        }
    }

    /**
     * In chain mode the outgoing channel to a peer sends through that peer's
     * chain; otherwise the generic sender is used.
     */
    @Override
    protected ConcurrentMessageSender createConcurrentMessageSender(final String remoteRootURI) {
        return chainMode ? new ChainMessageSender(this, remoteRootURI)
                : super.createConcurrentMessageSender(remoteRootURI);
    }

    /**
     * Chain mode: the default destination of a received message whose header
     * omits it, exactly as the data transceiver computed it — this side's
     * address on the connection, with the port this transport advertises.
     *
     * @param localHostAddress The local IP address of the connection.
     */
    URI localRootFor(final String localHostAddress) {
        final int port = (clientPort == 0) ? serverPort : clientPort;
        return new URI("maltcp://" + localHostAddress + ":" + port);
    }

    /**
     * @return The number of open chain-mode connections; 0 when not in chain
     * mode (for diagnostics and tests).
     */
    synchronized int chainConnectionCount() {
        return (chainChannels != null) ? chainChannels.connectionCount() : 0;
    }

    /**
     * @return Chain mode: how long a send waits for capacity on a full
     * connection, in milliseconds; -1 when disabled (wait until there is
     * capacity).
     */
    long admissionTimeoutMillis() {
        return chainSettings.admissionTimeoutMillis();
    }

    /**
     * Allows transport derived from this, where the message encoding is changed
     * for example, to easily replace the message transceiver without worrying
     * about the TCPIP connection
     *
     * @param socket the TCPIP socket
     * @return the new transceiver
     * @throws IOException if there is an error
     */
    protected TCPIPTransportDataTransceiver createDataTransceiver(Socket socket) throws IOException {
        RLOGGER.fine("TCPIPTransport.createDataTransceiver()");
        if (tcpNoDelay) {
            socket.setTcpNoDelay(true);
        }
        int port = ((clientPort == 0) ? serverPort : clientPort);
        return new TCPIPTransportDataTransceiver(socket, port, clientSockets);
    }

    /**
     * Provide a default IP address for this host
     *
     * @return The transport specific address part.
     * @throws MALException On error
     */
    private String getDefaultHost() throws MALException {
        try {
            Enumeration<NetworkInterface> nets = NetworkInterface.getNetworkInterfaces();

            for (NetworkInterface netint : Collections.list(nets)) {
                if (!netint.isLoopback()) {
                    for (InetAddress inetAddress : Collections.list(netint.getInetAddresses())) {
                        if (inetAddress instanceof Inet6Address) {
                            // Let's skip the support for IPv6 for the autohost mechanism!
                            continue;
                        }

                        final StringBuilder hostAddress = new StringBuilder();
                        hostAddress.append(inetAddress.getHostAddress());
                        return hostAddress.toString();
                    }
                }
            }
        } catch (SocketException ex) {
            Logger.getLogger(TCPIPTransport.class.getName()).log(Level.SEVERE,
                    "Something went wrong...", ex);
        }

        // Bind on the localhost
        return "127.0.0.1";
    }

    /**
     * Returns the service delimiter.
     *
     * @return The service delimiter.
     */
    public char getServiceDelim() {
        return addressing.getServiceDelim();
    }

    /**
     * Get a tuple from a URI which contains the host and port information.
     *
     * @param addr The address.
     * @return The connection tuple.
     * @throws MALException if URI is malformed.
     */
    private ConnectionTuple getConnectionParts(String addr) throws MALException {

        // decode address
        String targetAddress = addr.replaceAll(
                addressing.getProtocol() + addressing.getProtocolDelim(), "");
        targetAddress = targetAddress.replaceAll(addressing.getProtocol(), "");

        // remove service URI part, i.e. the part after the service delimiter
        int serviceIdx = targetAddress.indexOf(addressing.getServiceDelim());
        if (serviceIdx >= 0) {
            targetAddress = targetAddress.substring(0, serviceIdx);
        }
        targetAddress = targetAddress.replaceAll(
                Character.toString(addressing.getServiceDelim()), "");

        if (!targetAddress.contains(":")) {
            // malformed URI
            throw new MALException("Malformed URI: " + addr);
        }

        String host = targetAddress.split(":")[0];
        int port = Integer.parseInt(targetAddress.split(":")[1]);
        return new ConnectionTuple(host, port);
    }

    /**
     * A container class storing the host and port of some address.
     *
     * @author Rian van Gijlswijk
     *
     */
    public static class ConnectionTuple {

        public String host;
        public int port;

        public ConnectionTuple(String h, int p) {
            this.host = h;
            this.port = p;
        }
    }

    /**
     * This method returns a random port number to be used for differentiating
     * different MAL instances in the same host.
     *
     * @return the random, host unique port number
     */
    private int getRandomClientPort() {
        // https://en.wikipedia.org/wiki/Ephemeral_port
        // https://www.rfc-editor.org/rfc/rfc6335.html
        // The Dynamic Ports range, according to
        // RFC 6335, are defined in the range: 49152-65535
        int min = 49152;
        int max = 65535;
        return new Random().nextInt(max - min) + min;
    }

    @Override
    protected URI rerouteMessage(GENMessage message) {
        String uri = message.getHeader().getTo().getValue();

        if (aliasToIp.isEmpty()) {
            return new URI(uri);
        }

        int index = uri.indexOf("://") + 3;
        String protocol = uri.substring(0, index);
        String address = uri.substring(index);
        int portIndex = address.indexOf(":");
        String ip = address.substring(0, portIndex);
        String rest = address.substring(portIndex);

        if (aliasToIp.containsKey(ip)) {
            return new URI(protocol + aliasToIp.get(ip) + rest);
        } else {
            return new URI(uri);
        }
    }
}

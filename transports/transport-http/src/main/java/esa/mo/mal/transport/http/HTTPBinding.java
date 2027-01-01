/* ----------------------------------------------------------------------------
 * Copyright (C) 2024      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Transport - HTTP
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
package esa.mo.mal.transport.http;

import esa.mo.mal.impl.transport.BodyEncoding;
import esa.mo.mal.impl.transport.ChainChannel;
import esa.mo.mal.impl.transport.PacketToString;
import esa.mo.mal.impl.transport.TransportBinding;
import esa.mo.mal.impl.transport.TransportContext;
import esa.mo.mal.impl.transport.TransportMessage;
import esa.mo.mal.impl.transport.body.LazyMessageBody;
import esa.mo.mal.impl.transport.chain.ChainSettings;
import esa.mo.mal.transport.http.api.IHttpResponse;
import esa.mo.mal.transport.http.api.IHttpServer;
import esa.mo.mal.transport.http.receiving.HTTPClientProcessResponse;
import esa.mo.mal.transport.http.receiving.HTTPClientShutDown;
import esa.mo.mal.transport.http.receiving.HTTPContextHandlerNoEncoding;
import esa.mo.mal.transport.http.receiving.HTTPContextHandlerNoResponse;
import esa.mo.mal.transport.http.receiving.HTTPContextHandlerRequestResponse;
import esa.mo.mal.transport.http.receiving.HTTPHeaderAndBody;
import esa.mo.mal.transport.http.sending.HTTPMessageSender;
import esa.mo.mal.transport.http.sending.HTTPMessageSenderNoEncoding;
import esa.mo.mal.transport.http.sending.HTTPMessageSenderNoResponse;
import esa.mo.mal.transport.http.sending.HTTPMessageSenderRequestResponse;
import esa.mo.mal.transport.http.util.HttpApiImplException;
import esa.mo.mal.transport.http.util.HttpCompression;
import esa.mo.mal.transport.http.util.MALHttpHeaders;
import esa.mo.mal.transport.http.util.StatusCodeHelper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.BindException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.ConsoleHandler;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.*;
import org.ccsds.moims.mo.mal.encoding.MALElementInputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementOutputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.*;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;

/**
 * The binding of the MAL to HTTP.
 */
public final class HTTPBinding implements TransportBinding {

    /**
     * Always use HTTP requests to deliver MAL messages (the HTTP response is
     * "204 No Content" on all occasions), but do not encode the MAL message
     * header separately via HTTP headers
     */
    private static final int HTTP_BINDING_MODE_NO_ENCODING = 0;

    /**
     * Always use HTTP requests to deliver MAL messages (the HTTP response is
     * "204 No Content" on all occasions), and additionally encode the MAL
     * message header separately via HTTP headers
     */
    private static final int HTTP_BINDING_MODE_NO_RESPONSE = 1;

    /**
     * Use HTTP request/response paradigm to map as many interaction type
     * operations as possible for the remaining operations HTTP requests go in
     * the other direction (see Table 3-3 in recommended standard),
     */
    private static final int HTTP_BINDING_MODE_REQUEST_RESPONSE = 2;

    /**
     * Define the default encoder which is used in combination with this
     * transport. The actually used encoder can be set in the properties file of
     * the transport binding. This constant is merely used as reference
     */
    public static final String HTTP_DEFAULT_XML_ENCODER = "esa.mo.mal.encoder.xml.XMLStreamFactory";

    /**
     * The default request/response timeout in seconds. HTTP requests that take
     * longer than the timeout are rejected.
     */
    public static final int HTTP_DEFAULT_TIMEOUT = 60;

    /**
     * The timestamp format used by the HTTP transport.
     */
    public static final String TIMESTAMP_STRING_FORMAT = "yyyy-DDD'T'HH:mm:ss.SSS";

    /**
     * The selected HTTP binding mode
     */
    private final int selectedHttpBindingMode;

    /**
     * Whether the communication should be secured via SSL/TLS
     */
    private final boolean useHttps;
    private final int compressionLevel;

    /**
     * The Java KeyStore filename
     */
    private final String keystoreFilename;

    /**
     * The Java KeyStore password
     */
    private final String keystorePassword;

    /**
     * Logger
     */
    public static final Logger RLOGGER = Logger.getLogger("org.ccsds.moims.mo.mal.transport.http");

    /**
     * Port delimiter
     */
    private static final char PORT_DELIMITER = ':';

    /**
     * Server host, this can be one of the IP Addresses / hostnames of the host
     */
    private final String host;

    /**
     * The port that the HTTP transport listens for incoming connections
     */
    private int port;

    /**
     * Whether the port is a random one, because none is configured
     */
    private final boolean isRandomPort;

    /**
     * How many random ports are tried, if they are in use
     */
    private static final int RANDOM_PORT_ATTEMPTS = 100;

    /**
     * Holds the HTTP server
     */
    private IHttpServer server = null;

    /**
     * the AbstractHttpServer interface implementation
     */
    private final String abstractServerImpl;

    /**
     * the AbstractPostClient interface implementation
     */
    private final String abstractPostClientImpl;

    private int timeout = 0;

    /**
     * The open HTTP responses, for the answers that do not carry theirs: those
     * that an application creates without the MAL. The first of the requests
     * that have the same key is kept.
     */
    private final Map<OpenHttpResponse.Key, OpenHttpResponse> openHttpResponses
            = new ConcurrentHashMap<>();

    /**
     * This Executor can be used to run submitted tasks asynchronously (e.g.
     * deferred processing the HTTP response after sending the HTTP request).
     * Its threads do not keep the Java process alive.
     */
    private final ExecutorService executor = Executors.newCachedThreadPool(task -> {
        final Thread thread = new Thread(task, "HTTP_Response");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * The requests whose HTTP response has not been processed yet.
     */
    private final Set<HTTPClientShutDown> requests = ConcurrentHashMap.newKeySet();

    /**
     * The former switch between the transport chain and the generic per-peer
     * sender thread it replaced; ignored, as the transport always sends
     * through transport chains.
     */
    public static final String PROPERTY_CHAIN = "org.ccsds.moims.mo.mal.transport.http.chain";

    /**
     * Frames each priority class may queue per peer. Optional.
     */
    public static final String PROPERTY_EGRESS_CAPACITY
            = "org.ccsds.moims.mo.mal.transport.http.egresscapacity";

    /**
     * Octets each priority class may queue per peer before senders
     * of that class wait. Optional.
     */
    public static final String PROPERTY_EGRESS_BYTES
            = "org.ccsds.moims.mo.mal.transport.http.egressbytes";

    /**
     * How long, in milliseconds, a send waits for queue capacity;
     * zero or less waits without limit. Optional.
     */
    public static final String PROPERTY_ADMISSION_TIMEOUT
            = "org.ccsds.moims.mo.mal.transport.http.admissiontimeout";

    /**
     * "true" to stamp each outgoing message of a flow with its
     * order sequence (an orderSeq supplement), so that a receiver can restore
     * each flow's order. Optional; defaults to false, which keeps the bytes on
     * the wire those of the released transport.
     */
    public static final String PROPERTY_ORDERING
            = "org.ccsds.moims.mo.mal.transport.http.ordering";

    private static final String PROPERTY_PREFIX = "org.ccsds.moims.mo.mal.transport.http.";

    private final char serviceDelim;
    private final boolean supportsRouting;
    private final ChainSettings chainSettings;
    private TransportContext context;
    private HTTPChainChannels chainChannels;

    private static boolean aliasesLoaded = false;

    /**
     * Maps host aliases to their ip
     */
    private static final Map<String, String> aliasToIp = new ConcurrentHashMap<>();

    /**
     * Constructor.
     *
     * @param serviceDelim The delimiter to use for separating the URL
     * @param supportsRouting True if routing is supported by the naming
     * convention
     * @param properties The QoS properties.
     * @throws MALException On error.
     */
    public HTTPBinding(final char serviceDelim, final boolean supportsRouting,
            final Map properties) throws MALException {
        this.serviceDelim = serviceDelim;
        this.supportsRouting = supportsRouting;
        this.chainSettings = ChainSettings.parse(properties, PROPERTY_PREFIX);
        this.compressionLevel = HttpCompression.compressionLevel(properties);
        RLOGGER.info("HTTP transport using transport chains (" + chainSettings.describe()
                + ", compression " + ((compressionLevel == HttpCompression.NO_COMPRESSION)
                        ? "off" : "gzip level " + compressionLevel) + ")");

        // decode configuration
        if (properties != null) {
            loadHostAliases(properties);
            // host / ip adress
            if (properties.containsKey("org.ccsds.moims.mo.mal.transport.http.host")) {
                String hostName = (String) properties.get("org.ccsds.moims.mo.mal.transport.http.host");
                try {
                    this.host = InetAddress.getByName(hostName).getHostAddress();
                } catch (UnknownHostException ex) {
                    RLOGGER.log(Level.WARNING, "Cannot convert server hostname from properties file to IP address", ex);
                    throw new MALException("Cannot convert server hostname from properties file to IP address", ex);
                }
            } else {
                this.host = getDefaultHost();
            }

            // port
            this.isRandomPort = !properties.containsKey("org.ccsds.moims.mo.mal.transport.http.port");
            if (!isRandomPort) {
                try {
                    this.port = Integer.parseInt((String) properties.get("org.ccsds.moims.mo.mal.transport.http.port"));
                } catch (NumberFormatException ex) {
                    RLOGGER.log(Level.WARNING, "Cannot parse server port number from properties file to Integer", ex);
                    throw new MALException("Cannot parse server port number from properties file to Integer", ex);
                }
            } else {
                this.port = getRandomClientPort();
            }

            if (properties.containsKey("org.ccsds.moims.mo.mal.transport.http.serverimpl")) {
                this.abstractServerImpl = (String) properties.get("org.ccsds.moims.mo.mal.transport.http.serverimpl");
            } else {
                this.abstractServerImpl = "esa.mo.mal.transport.http.connection.JdkServer";
            }

            if (properties.containsKey("org.ccsds.moims.mo.mal.transport.http.clientimpl")) {
                this.abstractPostClientImpl = (String) properties
                        .get("org.ccsds.moims.mo.mal.transport.http.clientimpl");
            } else {
                this.abstractPostClientImpl = "esa.mo.mal.transport.http.connection.JdkClient";
            }

            // binding mode
            if (properties.containsKey("org.ccsds.moims.mo.mal.transport.http.bindingmode")) {
                String bindingMode = (String) properties.get("org.ccsds.moims.mo.mal.transport.http.bindingmode");
                if (bindingMode.equals("NoEncoding")) {
                    this.selectedHttpBindingMode = HTTP_BINDING_MODE_NO_ENCODING;
                } else if (bindingMode.equals("NoResponse")) {
                    this.selectedHttpBindingMode = HTTP_BINDING_MODE_NO_RESPONSE;
                } else // bindingMode.equals("RequestResponse")
                {
                    this.selectedHttpBindingMode = HTTP_BINDING_MODE_REQUEST_RESPONSE;
                }
            } else {
                this.selectedHttpBindingMode = HTTP_BINDING_MODE_REQUEST_RESPONSE;
            }

            // use https?
            if (properties.containsKey("org.ccsds.moims.mo.mal.transport.http.usehttps")) {
                String secure = (String) properties.get("org.ccsds.moims.mo.mal.transport.http.usehttps");
                if (secure.equals("true")) {
                    this.useHttps = true;
                    this.keystoreFilename = (String) properties
                            .get("org.ccsds.moims.mo.mal.transport.http.keystore.filename");
                    this.keystorePassword = (String) properties
                            .get("org.ccsds.moims.mo.mal.transport.http.keystore.password");
                } else {
                    this.useHttps = false;
                    this.keystoreFilename = null;
                    this.keystorePassword = null;
                }
            } else {
                this.useHttps = false;
                this.keystoreFilename = null;
                this.keystorePassword = null;
            }

            // debug mode
            Level parsedLevel = null;
            if (properties.containsKey("org.ccsds.moims.mo.mal.transport.http.debug")) {
                Object level = properties.get("org.ccsds.moims.mo.mal.transport.http.debug");

                if (level != null) {
                    try {
                        ConsoleHandler cHandler = new ConsoleHandler();
                        parsedLevel = Level.parse(level.toString());
                        RLOGGER.setLevel(parsedLevel);
                        cHandler.setLevel(parsedLevel);
                        RLOGGER.log(Level.INFO, "Setting logger to level {0}", RLOGGER.getLevel());
                        RLOGGER.addHandler(cHandler);
                    } catch (IllegalArgumentException ex) {
                        RLOGGER.log(Level.WARNING,
                                "The debug level supplied by the parameter"
                                + "org.ccsds.moims.mo.mal.transport.tcpip.debug does not exist!"
                                + "Please provide a java-logging compatible debug level.");
                    }
                }
            }

            // timeout
            this.timeout = HTTP_DEFAULT_TIMEOUT;
            if (properties.containsKey("org.ccsds.moims.mo.mal.transport.http.timeout")) {
                String timeoutProperty = (String) properties.get("org.ccsds.moims.mo.mal.transport.http.timeout");

                if (timeoutProperty != null && !timeoutProperty.isEmpty()) {
                    this.timeout = Integer.parseInt(timeoutProperty);
                }
            }
        } else {
            this.host = getDefaultHost();
            this.isRandomPort = true;
            this.port = getRandomClientPort();
            this.abstractServerImpl = "esa.mo.mal.transport.http.connection.JdkServer";
            this.abstractPostClientImpl = "esa.mo.mal.transport.http.connection.JdkClient";
            this.selectedHttpBindingMode = HTTP_BINDING_MODE_REQUEST_RESPONSE;
            this.useHttps = false;
            this.keystoreFilename = null;
            this.keystorePassword = null;
            this.timeout = HTTP_DEFAULT_TIMEOUT;
        }

        String bindingMode = "Request-response";
        if (this.selectedHttpBindingMode != HTTP_BINDING_MODE_REQUEST_RESPONSE) {
            if (this.selectedHttpBindingMode == HTTP_BINDING_MODE_NO_RESPONSE) {
                bindingMode = "No-response";
            } else {
                bindingMode = "No-encoding";
            }
        }
        RLOGGER.log(Level.INFO, "HTTP Selected binding mode: {0}", bindingMode);
        RLOGGER.log(Level.INFO, "HTTP Timeout: {0}", this.timeout);
    }

    /**
     * Rejects an encoding that cannot carry the MAL header, as the NoEncoding
     * binding mode carries the header in the message body only. The check
     * writes a header and reads it back, as a receiver does: an encoding that
     * leaves the header out (the XML encoding, which leaves it to the HTTP
     * headers of the other binding modes) would otherwise make every received
     * message undecodable.
     *
     * @throws MALException If the header does not survive the round trip.
     */
    private void checkEncodingWritesHeader() throws MALException {
        final MALElementStreamFactory factory = context.getStreamFactory();
        final Identifier from = new Identifier("malhttp://127.0.0.1:1/from");
        final Identifier to = new Identifier("malhttp://127.0.0.1:1/to");
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            final MALElementOutputStream out = factory.createOutputStream(bytes);
            out.writeHeader(new MALMessageHeader(from, new Blob(new byte[0]), to, new Time(0),
                    InteractionType.SEND, MALSendOperation.SEND_STAGE, 0L, new UShort(1),
                    new UShort(1), new UShort(1), new UOctet((short) 1), Boolean.FALSE,
                    new NamedValueList()));
            out.close();
        } catch (MALException | RuntimeException ex) {
            // Only an encoding shown to lose the header is rejected.
            RLOGGER.log(Level.FINE, "Could not check that the encoding writes the MAL header", ex);
            return;
        }
        MALMessageHeader decoded = null;
        try {
            decoded = factory.createInputStream(new ByteArrayInputStream(bytes.toByteArray()))
                    .readHeader(new MALMessageHeader());
        } catch (MALException | RuntimeException ex) {
            RLOGGER.log(Level.FINE, "The encoding could not read back a MAL header", ex);
        }
        if (decoded == null || !from.equals(decoded.getFrom()) || !to.equals(decoded.getTo())) {
            throw new MALException("The HTTP binding mode NoEncoding carries the MAL header"
                    + " in the message body, but the encoding " + factory.getClass().getName()
                    + " does not carry the header. Use the NoResponse or RequestResponse"
                    + " binding mode, or an encoding that writes the header (for example"
                    + " esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory).");
        }
    }

    private static void loadHostAliases(Map properties) {
        if (aliasesLoaded) {
            return;
        }

        int index = 0;
        while (true) {
            // remoteUri@alias@routedUri
            String ALIAS_PROPERTY_NAME = String.format("org.ccsds.moims.mo.mal.transport.http.hostalias.%d", index);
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

    @Override
    public char serviceDelimiter() {
        return serviceDelim;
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
        this.context = transportContext;
        if (this.selectedHttpBindingMode == HTTP_BINDING_MODE_NO_ENCODING) {
            checkEncodingWritesHeader();
        }
        chainChannels = new HTTPChainChannels(this, transportContext, chainSettings);
        bindServer();
        RLOGGER.log(Level.INFO, "HTTP Host/port: {0}", address());
    }

    /**
     * Creates the HTTP server and binds it to its port. A random port that is
     * in use is replaced by another one, so the port is known only after this.
     *
     * @throws MALException If the server could not be bound.
     */
    private synchronized void bindServer() throws MALException {
        for (int attempts = 1; server == null; attempts++) {
            try {
                final IHttpServer created = createServer();
                created.initServer(new InetSocketAddress(InetAddress.getByName(host), port),
                        useHttps, keystoreFilename, keystorePassword);
                server = created;
            } catch (UnknownHostException ex) {
                throw new MALException("Error initialising HTTP Server (UnknownHostException)", ex);
            } catch (HttpApiImplException ex) {
                if (!isRandomPort || attempts == RANDOM_PORT_ATTEMPTS || !isBindFailure(ex)) {
                    throw new MALException("Error initialising HTTP Server on " + address(), ex);
                }
                RLOGGER.log(Level.FINE, "The random port of {0} is in use", address());
                port = getRandomClientPort();
            }
        }
    }

    private static boolean isBindFailure(final Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof BindException) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void start() throws MALException {
        // this is always a server (i.e. listens for incoming connections)
        RLOGGER.log(Level.INFO, "Starting HTTP Transport on port {0} with useHttps set to {1}",
                new Object[]{port, useHttps});

        try {
            synchronized (this) {
                if (selectedHttpBindingMode == HTTP_BINDING_MODE_NO_ENCODING) {
                    server.addContextHandler(new HTTPContextHandlerNoEncoding(this));
                } else if (selectedHttpBindingMode == HTTP_BINDING_MODE_NO_RESPONSE) {
                    server.addContextHandler(new HTTPContextHandlerNoResponse(this));
                } else // selectedHttpBindingMode ==
                // HTTP_BINDING_MODE_REQUEST_RESPONSE
                {
                    server.addContextHandler(new HTTPContextHandlerRequestResponse(this));
                }

                // create thread that will listen for incoming connections
                server.startServer();
            }

            RLOGGER.log(Level.INFO, "Started HTTP Server Transport on port {0} with useHttps set to {1}",
                    new Object[]{port, useHttps});
        } catch (HttpApiImplException ex) {
            throw new MALException("Error starting HTTP Server on " + address(), ex);
        }
    }

    /**
     * Creates an instance of the AbstractHttpServer interface.
     *
     * @return the AbstractHttpServer implementation
     * @throws HttpApiImplException in case an error occurs when trying to
     * instantiate the AbstractHttpServer
     */
    protected IHttpServer createServer() throws HttpApiImplException {
        try {
            RLOGGER.log(Level.INFO, "Dynamicaly instantiating class with name: {0}", abstractServerImpl);
            IHttpServer serverImpl = (IHttpServer) Class.forName(abstractServerImpl)
                    .getDeclaredConstructor().newInstance();
            return serverImpl;
        } catch (ReflectiveOperationException ex) {
            throw new HttpApiImplException("HTTPBinding: " + ex.getClass().getSimpleName()
                    + " at createServer()", ex);
        }
    }

    @Override
    public synchronized void close() throws MALException {
        final HTTPChainChannels channels = chainChannels;
        chainChannels = null;
        if (channels != null) {
            channels.close();
        }
        openHttpResponses.clear();
        endRequests();

        try {
            synchronized (this) {
                if (null != server) {
                    server.stopServer();
                }
            }
        } catch (HttpApiImplException ex) {
            throw new MALException("Error stopping HTTP Server", ex);
        }
    }

    /**
     * Ends the requests that still wait for their HTTP response, as each one
     * keeps a thread and a connection. A reply has no receiver any more. The
     * other requests get some time first, because a provider delivers their
     * messages only after it has answered.
     */
    private void endRequests() {
        executor.shutdown();
        requests.stream().filter(HTTPClientProcessResponse.class::isInstance)
                .forEach(HTTPClientShutDown::cancel);
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                RLOGGER.log(Level.WARNING, "Messages that may not have been delivered, because "
                        + "the transport closes without the HTTP response to them: {0}",
                        requests.size());
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        requests.forEach(HTTPClientShutDown::cancel);
    }

    @Override
    public String address() {
        return host + PORT_DELIMITER + port;
    }

    /**
     * Provide a default IP address for this host
     *
     * @return The transport specific address part.
     * @throws MALException On error
     */
    private String getDefaultHost() throws MALException {
        try {
            final StringBuilder hostAddress = new StringBuilder();
            // Build MAL HTTP url string
            final InetAddress addr = InetAddress.getLocalHost();
            if (addr instanceof Inet6Address) {
                RLOGGER.fine("HTTP Address class is IPv6");
                hostAddress.append('[');
                hostAddress.append(addr.getHostAddress());
                hostAddress.append(']');
            } else if (addr instanceof Inet4Address) {
                hostAddress.append(addr.getHostAddress());
            }
            return hostAddress.toString();
        } catch (UnknownHostException ex) {
            throw new MALException("Could not determine local host address", ex);
        }
    }

    /**
     * This method returns a random port number to be used for differentiating
     * different MAL instances in the same host.
     *
     * @return the random port number, which can be in use
     */
    private int getRandomClientPort() {
        int min = 1024;
        int max = 65536;
        return new Random().nextInt(max - min) + min;
    }



    @Override
    public byte[] encode(final String destinationRootURI,
            final String destinationURI, final String targetURI,
            final TransportMessage msg) throws Exception {
        RLOGGER.log(Level.FINEST, "Header of msg to send: \n{0}", msg.getHeader().toString());

        if (selectedHttpBindingMode == HTTP_BINDING_MODE_NO_ENCODING) {
            return msg.internalEncodeByteMessage();
        } else {
            // encode the message
            StringBuilder sb = new StringBuilder();
            try {
                final ByteArrayOutputStream baos = new ByteArrayOutputStream();
                final MALElementOutputStream enc = context.getStreamFactory().createOutputStream(baos);
                sb.append("Raw message to send (HTTPTrans):\n");
                sb.append(getMessageBody(msg));
                msg.encodeMessage(context.getStreamFactory(), enc, baos, false);
                byte[] data = baos.toByteArray();
                sb.append("\nEncoded message to send (HTTPTrans):\n");
                sb.append(new String(data));
                RLOGGER.log(Level.FINEST, sb.toString());

                // message is encoded!
                RLOGGER.log(Level.FINE, "HTTP Sending data to {0} : {1}",
                        new Object[]{targetURI, new PacketToString(data)});
                return data;
            } catch (MALException ex) {
                RLOGGER.log(Level.FINEST, sb.toString());
                RLOGGER.log(Level.SEVERE, "GEN could not encode message!", ex);
                throw new MALTransmitErrorException(msg.getHeader(),
                        new BadEncodingException(null), null);
            }
        }
    }

    /**
     * @return The HTTP request/response timeout, which is also how long a send
     * waits for its message to be written; zero or negative waits
     * indefinitely.
     */
    @Override
    public long resultTimeoutMillis(final long deliveryTimeoutMillis) {
        return TimeUnit.SECONDS.toMillis(timeout);
    }

    String getMessageBody(TransportMessage msg) {

        if (msg.getBody() != null) {
            StringBuilder output = new StringBuilder();
            output.append(msg.getBody().getClass().getCanonicalName());
            output.append(" (");
            output.append(msg.getBody().getElementCount());
            output.append(")\n");
            for (int i = 0; i < msg.getBody().getElementCount(); i++) {
                try {
                    if (msg.getBody().getBodyElement(i, null) != null) {
                        output.append(" | ");
                        output.append(msg.getBody().getBodyElement(i, null).toString());
                    }
                } catch (Exception e) {
                    RLOGGER.log(Level.SEVERE, "HTTPXMLStreamWriter closing error: " + e.getMessage(), e);
                }
            }
            return output.toString();
        }
        return " --no body--";
    }

    /**
     * Returns the body encoding identifier named by the Content-Type and
     * X-MAL-Encoding headers.
     *
     * @param contentType The Content-Type header, may be null.
     * @param malEncoding The X-MAL-Encoding header, may be null.
     * @return the identifier, or -1 if the headers name no known encoding.
     * @see MALHttpHeaders#bodyEncodingIdOf(String, String, String)
     */
    public int bodyEncodingIdOf(String contentType, String malEncoding) {
        return MALHttpHeaders.bodyEncodingIdOf(contentType, malEncoding,
                context.getStreamFactory().getClass().getName());
    }

    /**
     * Decodes a received HTTP request or response into a message.
     *
     * @param messageSource The HTTP headers and body.
     * @return The message, or null for a response that carries none.
     * @throws MALException If the message cannot be decoded.
     */
    public TransportMessage decodeMessage(HTTPHeaderAndBody messageSource) throws MALException {
        RLOGGER.fine("HTTPBinding.createMessage:\n" + messageSource.toString());

        MALMessageHeader header = messageSource.getHeader();
        byte[] packetData = messageSource.getEncodedPacketData();
        int statusCode = messageSource.getStatusCode();

        TransportMessage returnable = null;

        // No content - response message not foreseen by the MAL interactions
        // CCSDS 524.3-R-0 Table 3-4
        if (statusCode == 204) {
            RLOGGER.warning("StatusCode 204 received");
            return null;
        }
        if (statusCode >= 400 && statusCode <= 511) {
            UInteger errorNumber = StatusCodeHelper.getMALErrorFromStatusCode(statusCode);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            MALElementOutputStream os = context.getStreamFactory().createOutputStream(baos);
            os.writeElement(errorNumber, null);
            os.writeElement(new Union("remote"), null);
            os.close();
            packetData = baos.toByteArray();
        }

        String encodedMsg = new String(packetData);
        StringBuilder sb = new StringBuilder();
        sb.append("Encoded received message:\n");
        sb.append(encodedMsg);

        // An error status carries no body of its own: the one built above is in
        // this transport's encoding.
        MALElementStreamFactory encFactory = statusCode >= 400
                ? context.getStreamFactory()
                : context.getStreamFactory(header, messageSource.getReplyHandle(),
                        messageSource.getBodyEncodingId());
        final ByteArrayInputStream bais = new ByteArrayInputStream(packetData);
        final MALElementInputStream enc = encFactory.createInputStream(bais);

        LazyMessageBody lazyBody = LazyMessageBody.createMessageBody(header, encFactory, enc);
        returnable = new TransportMessage(header, lazyBody, encFactory, context.getProperties());
        returnable.setReplyHandle(messageSource.getReplyHandle());

        sb.append("\nDecoded message:");
        sb.append(returnable.getBody().toString());
        RLOGGER.log(Level.FINEST, sb.toString());

        return returnable;
    }

    /**
     * Receives a message that the HTTP server or client decoded: it passes up
     * the inbound chain, whose ordering stage (when ordering is on) restores
     * each flow's order, before it reaches the MAL.
     *
     * @param message The decoded message; null (a response that carries no
     * message) is ignored.
     */
    public void receiveMessage(final TransportMessage message) {
        final HTTPChainChannels channels = chainChannels;
        if (message == null || channels == null) {
            return;
        }
        try {
            channels.received(message);
        } catch (MALException | RuntimeException ex) {
            RLOGGER.log(Level.WARNING, "Could not process a received HTTP message", ex);
        }
    }

    /**
     * Ends the interaction of a received message that was refused: the sender of
     * a request gets an error, and so does the consumer on this side in the
     * place of a reply.
     *
     * @param header The header of the message.
     * @param replyHandle The open HTTP response to the message, or null.
     * @param reason Why the message was refused.
     */
    public void refuseMessage(final MALMessageHeader header, final OpenHttpResponse replyHandle,
            final String reason) {
        RLOGGER.log(Level.WARNING, "{0} (from {1})", new Object[]{reason, header.getFrom()});
        final int type = header.getInteractionType().getValue();
        if (type == InteractionType.SEND_VALUE || (type == InteractionType.PUBSUB_VALUE
                && messageHasEmtpyHttpResponse(header))) {
            return; // Nobody waits for an answer
        }
        try {
            if (messageExpectsHttpResponse(header)) {
                context.returnError(header, replyHandle,
                        MALHelper.DELIVERY_FAILED_ERROR_NUMBER, reason);
                return;
            }
            final MALMessageHeader error = new MALMessageHeader(header.getFrom(),
                    header.getAuthenticationId(), header.getTo(), header.getTimestamp(),
                    header.getInteractionType(), header.getInteractionStage(),
                    header.getTransactionId(), header.getServiceArea(), header.getService(),
                    header.getOperation(), header.getAreaVersion(), true,
                    header.getSupplements());
            receiveMessage(new TransportMessage(error, context.getProperties(),
                    context.getStreamFactory(), MALHelper.DELIVERY_FAILED_ERROR_NUMBER,
                    new Union(reason)));
        } catch (MALException ex) {
            RLOGGER.log(Level.WARNING, "Could not return the error of a refused message", ex);
        } catch (MALInteractionException ex) {
            RLOGGER.log(Level.WARNING, "Could not create the error of a refused reply", ex);
        }
    }

    /**
     * Ends the interaction of a message that was sent, but whose HTTP exchange
     * failed, so that no answer will come. For a message that has no answer,
     * the failure is only logged.
     *
     * @param header The header of the message sent.
     * @param errorNumber The error number.
     * @param reason What happened in the exchange.
     */
    public void exchangeFailed(final MALMessageHeader header, final UInteger errorNumber,
            final String reason) {
        RLOGGER.log(Level.WARNING, "The HTTP exchange of a message to {0} failed: {1}",
                new Object[]{header.getTo(), reason});
        if (messageExpectsHttpResponse(header)) {
            context.transmitError(header, errorNumber, reason);
        }
    }

    @Override
    public ChainChannel connect(final MALMessageHeader msgHeader,
            final String remoteRootURI) throws MALException {
        final HTTPChainChannels channels = chainChannels;
        if (channels == null) {
            throw new MALException("The HTTP transport is closed");
        }
        return channels.connect(remoteRootURI);
    }

    /**
     * @return How long a send waits for capacity, in milliseconds; -1 if
     * disabled.
     */
    long admissionTimeoutMillis() {
        return chainSettings.admissionTimeoutMillis();
    }

    /**
     * Creates the HTTP sender of the configured binding mode.
     *
     * @return A new sender.
     */
    HTTPMessageSender createHttpMessageSender() {
        if (selectedHttpBindingMode == HTTP_BINDING_MODE_NO_ENCODING) {
            return new HTTPMessageSenderNoEncoding(this, abstractPostClientImpl);
        } else if (selectedHttpBindingMode == HTTP_BINDING_MODE_NO_RESPONSE) {
            return new HTTPMessageSenderNoResponse(this, abstractPostClientImpl);
        } else {
            return new HTTPMessageSenderRequestResponse(this, abstractPostClientImpl);
        }
    }

    @Override
    public URI route(final TransportMessage message) {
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

    /**
     * @return The stream factory of the transport's own encoding.
     */
    public MALElementStreamFactory getStreamFactory() {
        return context.getStreamFactory();
    }

    /**
     * @return The encoding of outgoing message bodies, or null if the stream
     * factory has no identifier.
     */
    public BodyEncoding getBodyEncoding() {
        return context.getBodyEncoding();
    }

    /**
     * Checks whether the communication should be secured via SSL/TLS.
     *
     * @return true if HTTPS should be used
     */
    public boolean useHttps() {
        return useHttps;
    }

    /**
     * @return The level at which the bodies sent are compressed in gzip, or
     * {@link HttpCompression#NO_COMPRESSION} (see {@link HttpCompression}).
     */
    public int compressionLevel() {
        return compressionLevel;
    }

    /**
     * Gets the filename of the Java KeyStore assigned to this transport.
     *
     * @return the KeyStore filename
     */
    public String getKeystoreFilename() {
        return keystoreFilename;
    }

    /**
     * Gets the password of the Java KeyStore assigned to this transport.
     *
     * @return the KeyStore password
     */
    public String getKeystorePassword() {
        return keystorePassword;
    }

    /**
     * Keeps the HTTP response to a request open for the answer of the MAL.
     *
     * @param request The header of the request.
     * @param response The HTTP response.
     * @return The reply handle of the request.
     */
    public OpenHttpResponse storeOpenHttpResponse(final MALMessageHeader request,
            final IHttpResponse response) {
        final OpenHttpResponse open = new OpenHttpResponse(new OpenHttpResponse.Key(
                request.getFrom().getValue(), request.getTo().getValue(),
                request.getTransactionId()), response);
        openHttpResponses.putIfAbsent(open.key(), open);
        return open;
    }

    /**
     * Returns the open HTTP response for an answer. It is returned once.
     *
     * @param answer The answer.
     * @return The HTTP response to the answered request, or null if there is
     * none, or none any more.
     */
    public IHttpResponse retrieveOpenHttpResponse(final MALMessage answer) {
        final Object handle = (answer instanceof TransportMessage)
                ? ((TransportMessage) answer).getReplyHandle() : null;
        final MALMessageHeader header = answer.getHeader();
        final OpenHttpResponse open = (handle instanceof OpenHttpResponse)
                ? (OpenHttpResponse) handle
                : openHttpResponses.get(new OpenHttpResponse.Key(header.getTo().getValue(),
                        header.getFrom().getValue(), header.getTransactionId()));
        if (open == null) {
            return null;
        }
        openHttpResponses.remove(open.key(), open);
        return open.take();
    }

    /**
     * Processes the HTTP response of a request asynchronously, unless the
     * transport closes before it arrives.
     *
     * @param request The request, which was sent.
     */
    public void runAsynchronousTask(final HTTPClientShutDown request) {
        requests.add(request);
        try {
            executor.execute(() -> {
                try {
                    request.run();
                } finally {
                    requests.remove(request);
                }
            });
        } catch (RejectedExecutionException ex) {
            // The transport has closed in the meantime
            requests.remove(request);
            request.cancel();
        }
    }

    /**
     * According to Table 3-3 in recommended standard, checks whether the MAL
     * interaction type and stage require the message to be a simple HTTP
     * request without the need for further processing.
     *
     * @param header the MALMessageHeader
     * @return true if the message is a simple HTTP request without having to
     * process the response
     */
    public static boolean messageHasEmtpyHttpResponse(MALMessageHeader header) {
        return (header.getInteractionType().getValue() == InteractionType.SEND_VALUE)
                || (header.getInteractionType().getValue() == InteractionType.INVOKE_VALUE
                && header.getInteractionStage().getValue() == MALInvokeOperation._INVOKE_RESPONSE_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.PROGRESS_VALUE
                && header.getInteractionStage().getValue() == MALProgressOperation._PROGRESS_UPDATE_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.PROGRESS_VALUE
                && header.getInteractionStage().getValue() == MALProgressOperation._PROGRESS_RESPONSE_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.PUBSUB_VALUE
                && header.getInteractionStage().getValue() == MALPubSubOperation._PUBLISH_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.PUBSUB_VALUE
                && header.getInteractionStage().getValue() == MALPubSubOperation._NOTIFY_STAGE);
    }

    /**
     * According to Table 3-3 in recommended standard, checks whether the MAL
     * interaction type and stage require the message to further process the
     * HTTP response for a subsequent MAL message after submitting the HTTP
     * request.
     *
     * @param header the MALMessageHeader
     * @return true if the message expects a subsequent MAL message encoded
     * within the HTTP response
     */
    public static boolean messageExpectsHttpResponse(MALMessageHeader header) {
        return (header.getInteractionType().getValue() == InteractionType.SUBMIT_VALUE
                && header.getInteractionStage().getValue() == MALSubmitOperation._SUBMIT_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.REQUEST_VALUE
                && header.getInteractionStage().getValue() == MALRequestOperation._REQUEST_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.INVOKE_VALUE
                && header.getInteractionStage().getValue() == MALInvokeOperation._INVOKE_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.PROGRESS_VALUE
                && header.getInteractionStage().getValue() == MALProgressOperation._PROGRESS_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.PUBSUB_VALUE
                && header.getInteractionStage().getValue() == MALPubSubOperation._REGISTER_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.PUBSUB_VALUE
                && header.getInteractionStage().getValue() == MALPubSubOperation._PUBLISH_REGISTER_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.PUBSUB_VALUE
                && header.getInteractionStage().getValue() == MALPubSubOperation._DEREGISTER_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.PUBSUB_VALUE
                && header.getInteractionStage().getValue() == MALPubSubOperation._PUBLISH_DEREGISTER_STAGE);
    }

    /**
     * According to Table 3-3 in recommended standard, checks whether the MAL
     * interaction type and stage require the message to be encoded and passed
     * directly within a HTTP response.
     *
     * @param header the MALMessageHeader
     * @return true if the message shall be passed within a HTTP response
     */
    public static boolean messageIsEncodedHttpResponse(MALMessageHeader header) {
        return (header.getInteractionType().getValue() == InteractionType.SUBMIT_VALUE
                && header.getInteractionStage().getValue() == MALSubmitOperation._SUBMIT_ACK_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.REQUEST_VALUE
                && header.getInteractionStage().getValue() == MALRequestOperation._REQUEST_RESPONSE_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.INVOKE_VALUE
                && header.getInteractionStage().getValue() == MALInvokeOperation._INVOKE_ACK_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.PROGRESS_VALUE
                && header.getInteractionStage().getValue() == MALProgressOperation._PROGRESS_ACK_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.PUBSUB_VALUE
                && header.getInteractionStage().getValue() == MALPubSubOperation._REGISTER_ACK_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.PUBSUB_VALUE
                && header.getInteractionStage().getValue() == MALPubSubOperation._PUBLISH_REGISTER_ACK_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.PUBSUB_VALUE
                && header.getInteractionStage().getValue() == MALPubSubOperation._DEREGISTER_ACK_STAGE)
                || (header.getInteractionType().getValue() == InteractionType.PUBSUB_VALUE
                && header.getInteractionStage().getValue() == MALPubSubOperation._PUBLISH_DEREGISTER_ACK_STAGE);
    }

    /**
     * Converts a byte array to its corresponding hexadecimal string.
     *
     * @param data the byte array to convert
     * @return the corresponding hexadecimal string
     */
    public static String byteArrayToHexString(final byte[] data) {
        final int HEX_MASK = 0xFF;
        final StringBuilder hexString = new StringBuilder();
        for (int i = 0; i < data.length; i++) {
            final String hex = Integer.toHexString(HEX_MASK & data[i]);
            if (hex.length() == 1) {
                hexString.append('0');
            }
            hexString.append(hex);
        }
        return hexString.toString();
    }

    /**
     * Converts a hexadecimal string to its corresponding byte array.
     *
     * @param s the hexadecimal string to convert
     * @return the corresponding byte array
     */
    public static byte[] hexStringToByteArray(final String s) {
        final int len = s.length();
        final byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            data[i / 2] = (byte) ((Character.digit(s.charAt(i), 16) << 4) + Character.digit(s.charAt(i + 1), 16));
        }
        return data;
    }
}

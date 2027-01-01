/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO RMI Transport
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
package esa.mo.mal.transport.rmi;

import esa.mo.mal.impl.transport.ChainChannel;
import esa.mo.mal.impl.transport.PeerChannels;
import esa.mo.mal.impl.transport.TransportBinding;
import esa.mo.mal.impl.transport.TransportContext;
import esa.mo.mal.impl.transport.TransportMessage;
import esa.mo.mal.impl.transport.UnreadableMessageLog;
import esa.mo.mal.impl.transport.body.LazyMessageBody;
import esa.mo.mal.impl.transport.chain.ChainSettings;
import java.io.ByteArrayInputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.MalformedURLException;
import java.net.UnknownHostException;
import java.rmi.NotBoundException;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.DeliveryFailedException;
import org.ccsds.moims.mo.mal.DestinationUnknownException;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.encoding.MALElementInputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;
import org.ccsds.moims.mo.mal.transport.chain.Link;

/**
 * The binding of the MAL to RMI: messages are sent by calling the peer's RMI
 * registry, and received through this transport's own (one-way links, one
 * inbound chain for every call received and one outgoing chain per peer).
 */
public final class RMIBinding implements TransportBinding {

    /**
     * Logger
     */
    public static final java.util.logging.Logger RLOGGER = Logger.getLogger(
            "org.ccsds.moims.mo.mal.transport.rmi");
    /**
     * System property to set the host name used locally.
     */
    public static final String RMI_HOSTNAME_PROPERTY = "org.ccsds.moims.mo.mal.transport.rmi.host";
    /**
     * The former switch between transport chains and the generic sender
     * threads they replaced; ignored, as the transport always runs on
     * transport chains (one inbound chain, one outgoing chain per peer).
     */
    public static final String PROPERTY_CHAIN = "org.ccsds.moims.mo.mal.transport.rmi.chain";
    /**
     * The outgoing frames per priority class and peer before
     * senders of that class wait. Optional; defaults to 32.
     */
    public static final String PROPERTY_EGRESS_CAPACITY
            = "org.ccsds.moims.mo.mal.transport.rmi.egresscapacity";
    /**
     * The bytes per priority class and peer queued before senders
     * of that class wait (a high-water mark). Optional; defaults to 4194304
     * (4 MiB).
     */
    public static final String PROPERTY_EGRESS_BYTES
            = "org.ccsds.moims.mo.mal.transport.rmi.egressbytes";
    /**
     * How long, in milliseconds, a send waits for capacity before
     * failing with a delivery failure. Zero or negative disables the limit.
     * Defaults to 10000.
     */
    public static final String PROPERTY_ADMISSION_TIMEOUT
            = "org.ccsds.moims.mo.mal.transport.rmi.admissiontimeout";

    /**
     * "true" to stamp each outgoing message of a flow with its
     * order sequence (an orderSeq supplement), so that a receiver can restore
     * each flow's order. Optional; defaults to false, which keeps the bytes on
     * the wire those of the released transport.
     */
    public static final String PROPERTY_ORDERING
            = "org.ccsds.moims.mo.mal.transport.rmi.ordering";
    private static final String PROPERTY_PREFIX = "org.ccsds.moims.mo.mal.transport.rmi.";
    private static final char RMI_PORT_DELIM = ':';
    private final String serverHost;
    /**
     * The URI scheme prefix of this transport, used to reject a connection to a
     * target that is not addressed through this transport.
     */
    private final String uriScheme;
    private final ChainSettings chainSettings;
    private TransportContext context;
    private int portNumber;
    private PeerChannels chainChannels;

    /**
     * Constructor.
     *
     * @param protocol The protocol string.
     * @param properties The QoS properties.
     * @throws MALException On error.
     */
    public RMIBinding(final String protocol, final Map properties) throws MALException {
        this.uriScheme = protocol + "://";

        String lhost = null;
        if ((properties != null) && (properties.containsKey(RMI_HOSTNAME_PROPERTY))) {
            lhost = (String) properties.get(RMI_HOSTNAME_PROPERTY);
        }
        this.serverHost = lhost;
        this.chainSettings = ChainSettings.parse(properties, PROPERTY_PREFIX);
        RLOGGER.info("RMI transport using transport chains (" + chainSettings.describe() + ")");
    }

    @Override
    public char serviceDelimiter() {
        return '-';
    }

    @Override
    public ChainSettings chainSettings() {
        return chainSettings;
    }

    @Override
    public boolean supportsRouting() {
        return true;
    }

    @Override
    public void open(final TransportContext transportContext) throws MALException {
        this.context = transportContext;
        // Constrain the Java deserialization performed by the client-side
        // Naming.lookup() before any outbound connection can be made.
        RMISerialFilter.install();

        final RMILinkDriver driver = RMILinkDriver.open(chainSettings.maxMessageBytes());
        portNumber = driver.port();
        RLOGGER.log(Level.FINE, "RMI Creating registry on port {0}", portNumber);
        // One inbound chain for every call received, and one outgoing chain
        // per peer: RMI does not identify the caller, so replies are sent by
        // calling the sender's registry.
        chainChannels = new PeerChannels(transportContext, driver, chainSettings,
                this::decodeReceived);
    }

    @Override
    public String address() throws MALException {
        final StringBuilder transportAddress = new StringBuilder();

        transportAddress.append(getHostName(serverHost));
        transportAddress.append(RMI_PORT_DELIM);
        transportAddress.append(portNumber);
        transportAddress.append('/');
        transportAddress.append(portNumber);

        return transportAddress.toString();
    }

    @Override
    public void start() throws MALException {
        chainChannels.start();
    }

    @Override
    public void close() throws MALException {
        if (chainChannels != null) {
            chainChannels.close();
            chainChannels = null;
        }
    }

    @Override
    public ChainChannel connect(final MALMessageHeader msgHeader,
            final String remoteRootURI) throws MALException, MALTransmitErrorException {
        RLOGGER.log(Level.FINE,
                "RMI received request to create connections to URI: {0}", remoteRootURI);

        // The target comes from the To field, which for an error reply is the
        // From field of the received message. Reject a target that is not an
        // RMI URI of this transport so the sender cannot be redirected to
        // another scheme.
        if (remoteRootURI == null || !remoteRootURI.startsWith(uriScheme)) {
            RLOGGER.log(Level.WARNING,
                    "RMI refusing to connect to a target that is not a {0} URI: {1}",
                    new Object[]{uriScheme, remoteRootURI});
            throw new MALTransmitErrorException(msgHeader,
                    new DestinationUnknownException(null), null);
        }

        try {
            return chainChannels.connect(remoteRootURI);
        } catch (MALException ex) {
            final boolean unknown = ex.getCause() instanceof NotBoundException
                    || ex.getCause() instanceof MalformedURLException;
            RLOGGER.log(Level.WARNING, "RMI could not connect to: " + remoteRootURI, ex);
            throw new MALTransmitErrorException(msgHeader, unknown
                    ? new DestinationUnknownException(null)
                    : new DeliveryFailedException(null), null);
        }
    }

    @Override
    public byte[] encode(final String destinationRootURI,
            final String destinationURI, final String targetURI,
            final TransportMessage msg) throws Exception {
        return msg.internalEncodeByteMessage();
    }

    /**
     * Decodes a received message.
     *
     * @param packet The received bytes.
     * @return The message.
     * @throws MALException If the header cannot be decoded.
     */
    public TransportMessage decodeMessage(final byte[] packet) throws MALException {
        final MALElementStreamFactory encFactory = context.getStreamFactory();
        final ByteArrayInputStream bais = new ByteArrayInputStream(packet);
        final MALElementInputStream enc = encFactory.createInputStream(bais);

        final MALMessageHeader header = enc.readHeader(new MALMessageHeader());
        final LazyMessageBody lazyBody = LazyMessageBody.createMessageBody(header, encFactory, enc);
        return new TransportMessage(header, lazyBody, encFactory, context.getProperties());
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
     * Provide an IP address for this host
     *
     * @param preferredHostname The preferred host name, may be NULL in which
     * case the name will be calculated.
     * @return The transport specific address part.
     * @throws MALException On error
     */
    private static String getHostName(String preferredHostname) throws MALException {
        if (preferredHostname == null) {
            try {
                // Build RMI url string
                final InetAddress addr = Inet4Address.getLocalHost();
                final StringBuilder hostAddress = new StringBuilder();
                if (addr instanceof Inet6Address) {
                    RLOGGER.fine("RMI Address class is IPv6");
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

        return preferredHostname;
    }
}

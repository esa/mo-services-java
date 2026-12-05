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

import esa.mo.mal.impl.transport.chain.ChainSettings;
import esa.mo.mal.transport.gen.GENMessage;
import esa.mo.mal.transport.gen.Transport;
import esa.mo.mal.transport.gen.body.LazyMessageBody;
import esa.mo.mal.transport.gen.sending.ChainMessageSender;
import esa.mo.mal.transport.gen.sending.ConcurrentMessageSender;
import esa.mo.mal.transport.gen.sending.MessageSender;
import esa.mo.mal.transport.gen.sending.OutgoingMessageHolder;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.MalformedURLException;
import java.net.UnknownHostException;
import java.rmi.NotBoundException;
import java.rmi.RemoteException;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.DeliveryFailedException;
import org.ccsds.moims.mo.mal.DestinationUnknownException;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.broker.MALBrokerBinding;
import org.ccsds.moims.mo.mal.encoding.MALElementInputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.QoSLevel;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;

/**
 * An implementation of the transport interface for the RMI protocol.
 */
public class RMITransport extends Transport<byte[], byte[]> {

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
     * Set to {@code true} to carry messages through transport chains (one
     * inbound chain, one outgoing chain per peer) instead of the generic
     * sender threads. The wire format is unchanged. Defaults to false.
     */
    public static final String PROPERTY_CHAIN = "org.ccsds.moims.mo.mal.transport.rmi.chain";
    /**
     * Chain mode: the outgoing frames per priority class and peer before
     * senders of that class wait. Optional; defaults to 32.
     */
    public static final String PROPERTY_EGRESS_CAPACITY
            = "org.ccsds.moims.mo.mal.transport.rmi.egresscapacity";
    /**
     * Chain mode: the bytes per priority class and peer queued before senders
     * of that class wait (a high-water mark). Optional; defaults to 4194304
     * (4 MiB).
     */
    public static final String PROPERTY_EGRESS_BYTES
            = "org.ccsds.moims.mo.mal.transport.rmi.egressbytes";
    /**
     * Chain mode: how long, in milliseconds, a send waits for capacity before
     * failing with a delivery failure. Zero or negative disables the limit.
     * Defaults to 10000.
     */
    public static final String PROPERTY_ADMISSION_TIMEOUT
            = "org.ccsds.moims.mo.mal.transport.rmi.admissiontimeout";

    /**
     * Chain mode: "true" to stamp each outgoing message of a flow with its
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
    private Registry registry;
    private int portNumber;
    private UnicastRemoteObject ourRMIinterface;
    private final boolean chainMode;
    private final ChainSettings chainSettings;
    private RMIChainChannels chainChannels;

    /**
     * Constructor.
     *
     * @param protocol The protocol string.
     * @param properties The QoS properties.
     * @throws MALException On error.
     */
    public RMITransport(final String protocol, final java.util.Map properties) throws MALException {
        super(protocol, '-', true, properties);

        this.uriScheme = protocol + "://";

        String lhost = null;

        if ((properties != null) && (properties.containsKey(RMI_HOSTNAME_PROPERTY))) {
            lhost = (String) properties.get(RMI_HOSTNAME_PROPERTY);
        }

        this.serverHost = lhost;
        this.chainSettings = ChainSettings.parse(properties, PROPERTY_PREFIX);
        this.chainMode = chainSettings.enabled();
        if (chainMode) {
            RLOGGER.info("RMITransport using chain mode (" + chainSettings.describe() + ")");
        }
    }

    @Override
    public void init() throws MALException {
        // Constrain the Java deserialization performed by the client-side
        // Naming.lookup() before any outbound connection can be made.
        RMISerialFilter.install();

        if (chainMode) {
            final RMILinkDriver driver = RMILinkDriver.open();
            portNumber = driver.port();
            RLOGGER.log(Level.FINE, "RMI Creating registry on port {0}", portNumber);
            super.init();
            chainChannels = new RMIChainChannels(this, driver, chainSettings);
            chainChannels.start();
            return;
        }

        // Port numbers above 1023 are up for grabs on any machine....
        int iRmiPort = 1024;
        while (true) {
            try {
                registry = java.rmi.registry.LocateRegistry.createRegistry(iRmiPort);
                // Got a valid port number, lets get out of here...
                break;
            } catch (RemoteException e) {
                // Port already in use, lets try the next one...
                ++iRmiPort;
            }
        }

        portNumber = iRmiPort;
        RLOGGER.log(Level.FINE, "RMI Creating registry on port {0}", portNumber);

        super.init();

        try {
            ourRMIinterface = new RMIReceiveImpl(this);
            registry.rebind(String.valueOf(portNumber), ourRMIinterface);
            RLOGGER.log(Level.INFO, "RMI Bound to registry on port {0}", portNumber);
        } catch (RemoteException ex) {
            throw new MALException("Error initialising RMI connection", ex);
        }
    }

    @Override
    protected String createTransportAddress() throws MALException {
        final StringBuilder transportAddress = new StringBuilder();

        transportAddress.append(getHostName(serverHost));
        transportAddress.append(RMI_PORT_DELIM);
        transportAddress.append(portNumber);
        transportAddress.append('/');
        transportAddress.append(portNumber);

        return transportAddress.toString();
    }

    @Override
    public MALBrokerBinding createBroker(final String localName,
            final Blob authenticationId,
            final QoSLevel[] expectedQos,
            final UInteger priorityLevelNumber,
            final Map defaultQoSProperties) throws MALException {
        // not support by RMI transport
        return null;
    }

    @Override
    public MALBrokerBinding createBroker(final MALEndpoint endpoint,
            final Blob authenticationId,
            final QoSLevel[] qosLevels,
            final UInteger priorities,
            final Map properties) throws MALException {
        // not support by RMI transport
        return null;
    }

    @Override
    public boolean isSupportedInteractionType(final InteractionType type) {
        // Supports all IPs except Pub Sub
        return InteractionType.PUBSUB.getValue() != type.getValue();
    }

    @Override
    public boolean isSupportedQoSLevel(final QoSLevel qos) {
        // The transport only supports BESTEFFORT in reality but this is only 
        // a test transport so we say it supports all
        return true;
    }

    @Override
    public void close() throws MALException {
        super.close();

        if (chainChannels != null) {
            chainChannels.close();
            chainChannels = null;
            return;
        }

        try {
            registry.unbind(String.valueOf(portNumber));
            UnicastRemoteObject.unexportObject(ourRMIinterface, true);
            UnicastRemoteObject.unexportObject(registry, true);
        } catch (java.rmi.NotBoundException ex) {
            // NoOp
        } catch (RemoteException ex) {
            // NoOp
        }

        registry = null;
        ourRMIinterface = null;
    }

    @Override
    protected MessageSender<byte[]> createMessageSender(MALMessageHeader msgHeader,
            String remoteRootURI) throws MALException, MALTransmitErrorException {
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

        if (chainMode) {
            try {
                return chainChannels.connect(remoteRootURI).sender();
            } catch (MALException ex) {
                final boolean unknown = ex.getCause() instanceof NotBoundException
                        || ex.getCause() instanceof MalformedURLException;
                RLOGGER.log(Level.WARNING, "RMI could not connect to: " + remoteRootURI, ex);
                throw new MALTransmitErrorException(msgHeader, unknown
                        ? new DestinationUnknownException(null)
                        : new DeliveryFailedException(null), null);
            }
        }

        try {
            return new RMIMessageSender(remoteRootURI); // create new sender for this URI
        } catch (NotBoundException e) {
            RLOGGER.log(Level.WARNING, "(1) RMI could not connect to: " + remoteRootURI, e);
            throw new MALTransmitErrorException(msgHeader,
                    new DestinationUnknownException(null),
                    null);
        } catch (IOException e) {
            RLOGGER.log(Level.WARNING, "(2) RMI could not connect to: " + remoteRootURI, e);
            throw new MALTransmitErrorException(msgHeader,
                    new DeliveryFailedException(null),
                    null);
        }
    }

    @Override
    public GENMessage decodeMessage(byte[] packet) throws MALException {
        MALElementStreamFactory encFactory = getStreamFactory();
        final ByteArrayInputStream bais = new ByteArrayInputStream(packet);
        final MALElementInputStream enc = encFactory.createInputStream(bais);

        MALMessageHeader header = enc.readHeader(new MALMessageHeader());
        LazyMessageBody lazyBody = LazyMessageBody.createMessageBody(header, encFactory, enc);
        return new GENMessage(header, lazyBody, encFactory, qosProperties);
    }

    @Override
    protected OutgoingMessageHolder<byte[]> encodeMessage(
            String destinationRootURI,
            String destinationURI,
            Object multiSendHandle,
            boolean lastForHandle,
            String targetURI,
            GENMessage msg) throws Exception {
        return new OutgoingMessageHolder<byte[]>(10,
                destinationRootURI,
                destinationURI,
                multiSendHandle,
                lastForHandle,
                msg,
                msg.internalEncodeByteMessage()
        );
    }

    /**
     * Provide an IP address for this host
     *
     * @param preferredHostname The preferred host name, may be NULL in which
     * case the name will be calculated.
     * @return The transport specific address part.
     * @throws MALException On error
     */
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
     * @return Chain mode: how long a send waits for capacity, in milliseconds;
     * -1 when disabled.
     */
    long admissionTimeoutMillis() {
        return chainSettings.admissionTimeoutMillis();
    }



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

/* ----------------------------------------------------------------------------
 * Copyright (C) 2015      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO SPP Transport Framework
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
package esa.mo.mal.transport.spp;

import esa.mo.mal.impl.transport.ChainChannel;
import esa.mo.mal.impl.transport.MessageFactory;
import esa.mo.mal.impl.transport.PeerChannels;
import esa.mo.mal.impl.transport.TransportAddressing;
import esa.mo.mal.impl.transport.TransportBinding;
import esa.mo.mal.impl.transport.TransportContext;
import esa.mo.mal.impl.transport.TransportMessage;
import esa.mo.mal.impl.transport.UnreadableMessageLog;
import esa.mo.mal.impl.transport.body.LazyMessageBody;
import esa.mo.mal.impl.transport.chain.ChainSettings;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.encoding.MALElementInputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.Link;

/**
 * The binding of the MAL to Space Packets. A concrete transport supplies an
 * {@link SPPLinkLayer}: the link driver that carries the Space Packets and its
 * addressing (the transport address and, where it differs from the
 * binding's, the APID qualifier of received packets and the naming of
 * endpoints).
 *
 * <p>
 * The link driver's contract: each frame sent on a link holds the Space
 * Packets of one message, back to back (see {@link #packets(ByteBuffer)}), and
 * each frame received is one Space Packet. The binding segments and
 * reassembles messages itself.
 *
 * <p>
 * The chain settings of {@link ChainSettings} apply under the prefix
 * {@value #CHAIN_PROPERTY_PREFIX}. Ordering and reliability carry their fields
 * in the MAL header supplements, and so require the secondary header of CCSDS
 * 524.1-W-2 ({@link #SECONDARY_HEADER_VERSION_PROPERTY}).
 */
public final class SPPBinding implements TransportBinding {

    /**
     * Logger
     */
    public static final java.util.logging.Logger LOGGER = Logger.getLogger(
            "org.ccsds.moims.mo.mal.transport.spp");

    /**
     * Whether the body is encoded with the fixed-length binary encoding rather
     * than the variable-length one.
     */
    public static final String ENCODE_BODY_FIXED = "org.ccsds.moims.mo.malspp.isFixedBody";
    /**
     * Whether outgoing packets are telecommands (TC) rather than telemetry
     * (TM).
     */
    public static final String IS_TC_PACKET_PROPERTY = "org.ccsds.moims.mo.malspp.isTcPacket";
    /**
     * The largest Space Packet, in octets; a longer message is segmented.
     */
    public static final String SEGMENT_MAX_SIZE_PROPERTY = "org.ccsds.moims.mo.malspp.segmentMaxSize";
    /**
     * The APID qualifier of this transport.
     */
    public static final String APID_QUALIFIER_PROPERTY = "org.ccsds.moims.mo.malspp.apidQualifier";
    /**
     * The APID of this transport.
     */
    public static final String APID_PROPERTY = "org.ccsds.moims.mo.malspp.apid";
    /**
     * Whether an endpoint URI ends with a sub-identifier; {@code false} to
     * omit it.
     */
    public static final String APPEND_ID_TO_URI = "org.ccsds.moims.mo.malspp.appendIdToUri";
    /**
     * Whether the secondary header carries the authentication identifier.
     */
    public static final String AUTHENTICATION_ID_FLAG
            = "org.ccsds.moims.mo.malspp.authenticationIdFlag";
    /**
     * Whether the secondary header flags announce a domain (a MAL v2 field
     * that this binding does not encode).
     */
    public static final String DOMAIN_FLAG = "org.ccsds.moims.mo.malspp.domainFlag";
    /**
     * Whether the secondary header flags announce a network zone (a MAL v2
     * field that this binding does not encode).
     */
    public static final String NETWORK_ZONE_FLAG = "org.ccsds.moims.mo.malspp.networkZoneFlag";
    /**
     * Whether the secondary header flags announce a priority (a MAL v2 field
     * that this binding does not encode).
     */
    public static final String PRIORITY_FLAG = "org.ccsds.moims.mo.malspp.priorityFlag";
    /**
     * Whether the secondary header flags announce a session name (a MAL v2
     * field that this binding does not encode).
     */
    public static final String SESSION_NAME_FLAG = "org.ccsds.moims.mo.malspp.sessionNameFlag";
    /**
     * Whether the secondary header carries the timestamp.
     */
    public static final String TIMESTAMP_FLAG = "org.ccsds.moims.mo.malspp.timestampFlag";
    /**
     * The time, in milliseconds, after which a segmented message that is
     * still incomplete is discarded. Optional; zero or less never discards one.
     */
    public static final String REASSEMBLY_TIMEOUT_PROPERTY = "org.ccsds.moims.mo.malspp.reassemblyTimeout";
    /**
     * The reassembly timeout used when the property is not set: 60 seconds.
     */
    public static final long DEFAULT_REASSEMBLY_TIMEOUT_MILLIS = 60000;
    private static final long EXPIRY_SWEEP_INTERVAL_NANOS = 1000000000L;
    /**
     * How long, in milliseconds, a send waits for its packets to be written
     * before failing. Optional; zero or less waits without limit.
     */
    public static final String RESULT_TIMEOUT_PROPERTY = "org.ccsds.moims.mo.malspp.resultTimeout";
    /**
     * The result timeout used when the property is not set: 10 seconds, as for
     * the TCP/IP transport.
     */
    public static final long DEFAULT_RESULT_TIMEOUT_MILLIS = 10000;
    /**
     * The prefix of the chain settings (egress limits, ordering).
     */
    public static final String CHAIN_PROPERTY_PREFIX = "org.ccsds.moims.mo.malspp.";
    /**
     * The secondary header layout of the packets sent, by its Version Number:
     * {@value SPPMessageHeader#VERSION_524_1_B_1} for CCSDS 524.1-B-1 (the
     * default), {@value SPPMessageHeader#VERSION_524_1_W_2} for CCSDS
     * 524.1-W-2 (draft 0.1), which carries the MAL header supplements and is
     * required by the ordering and reliability settings. Packets of either
     * layout are received. Set per transport, as the chain settings are.
     */
    public static final String SECONDARY_HEADER_VERSION_PROPERTY
            = "org.ccsds.moims.mo.malspp.secondaryHeaderVersion";

    private final SPPConfiguration defaultConfiguration;
    private final SPPURIRepresentation uriRep;
    private final SPPSourceSequenceCounterSimple ssc;
    private final int defaultApidQualifier;
    private final int defaultApid;
    private final Map<QualifiedApid, SPPConfiguration> apidConfigurations = new HashMap<>();
    private final Map<QualifiedApid, Map<Long, SPPSegmentsHandler>> segmentHandlers = new HashMap<>();
    private final String protocolDelim;
    private final char serviceDelim;
    private final char routingDelim;
    private final boolean supportsRouting;
    private final SPPLinkLayer linkLayer;
    /**
     * The stream factory configured for message headers, or null to use the
     * transport's own.
     */
    private final MALElementStreamFactory configuredHeaderFactory;
    private TransportContext context;
    private final AtomicInteger uniqueIdGenerator = new AtomicInteger(0);
    private final long reassemblyTimeoutNanos;
    private final long resultTimeoutMillis;
    private final ChainSettings chainSettings;
    private final int secondaryHeaderVersion;
    private PeerChannels chainChannels;
    private long lastExpirySweepNanos = System.nanoTime();

    /**
     * Constructor.
     *
     * @param configuration The SPP configuration.
     * @param uriRep The URI representation.
     * @param ssc The source sequence counter.
     * @param protocolDelim The delimiter between the protocol and the address.
     * @param serviceDelim The delimiter before the routing part.
     * @param routingDelim The delimiter of a routed URI.
     * @param supportsRouting True if the naming supports routing.
     * @param properties The transport's properties.
     * @param linkLayer The link layer of the concrete transport.
     * @throws MALException If a property has an invalid value.
     */
    public SPPBinding(final SPPConfiguration configuration, final SPPURIRepresentation uriRep,
            final SPPSourceSequenceCounterSimple ssc, final String protocolDelim,
            final char serviceDelim, final char routingDelim, final boolean supportsRouting,
            final Map properties, final SPPLinkLayer linkLayer) throws MALException {
        this.protocolDelim = protocolDelim;
        this.serviceDelim = serviceDelim;
        this.routingDelim = routingDelim;
        this.supportsRouting = supportsRouting;
        this.linkLayer = linkLayer;
        this.defaultConfiguration = configuration;
        this.uriRep = uriRep;
        this.ssc = ssc;

        int aq = -1;
        int a = 1;

        // decode configuration
        if (properties != null) {
            if (properties.containsKey(APID_QUALIFIER_PROPERTY)) {
                aq = Integer.parseInt((String) properties.get(APID_QUALIFIER_PROPERTY));
            }

            if (properties.containsKey(APID_PROPERTY)) {
                a = Integer.parseInt((String) properties.get(APID_PROPERTY));
            }
        }

        this.defaultApidQualifier = aq;
        this.defaultApid = a;
        this.reassemblyTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(
                millisProperty(properties, REASSEMBLY_TIMEOUT_PROPERTY, DEFAULT_REASSEMBLY_TIMEOUT_MILLIS));
        this.resultTimeoutMillis = millisProperty(properties, RESULT_TIMEOUT_PROPERTY,
                DEFAULT_RESULT_TIMEOUT_MILLIS);
        this.chainSettings = ChainSettings.parse(properties, CHAIN_PROPERTY_PREFIX);
        this.secondaryHeaderVersion = secondaryHeaderVersion(properties);
        if ((chainSettings.ordering() || chainSettings.reliability())
                && secondaryHeaderVersion != SPPMessageHeader.VERSION_524_1_W_2) {
            // Both carry their sequence in the MAL header supplements, which
            // only the secondary header of CCSDS 524.1-W-2 has.
            throw new MALException("Properties " + CHAIN_PROPERTY_PREFIX + ChainSettings.ORDERING
                    + " and " + CHAIN_PROPERTY_PREFIX + ChainSettings.RELIABILITY
                    + " require the MAL header supplements, which the secondary header of"
                    + " CCSDS 524.1-B-1 does not carry: set " + SECONDARY_HEADER_VERSION_PROPERTY
                    + " to " + SPPMessageHeader.VERSION_524_1_W_2 + " (CCSDS 524.1-W-2)");
        }

        MALElementStreamFactory lsf = null;
        try {
            lsf = MALElementStreamFactory.newFactory("malspp_header", properties);
        } catch (MALException ex) {
            // body and header should be the same encoder then
            LOGGER.info("No separate stream encoder configured for SPP header");
        }
        configuredHeaderFactory = lsf;
    }

    /**
     * Reads the secondary header version: the default when it is not set or
     * blank.
     *
     * @param properties The transport properties, or null.
     * @return {@link SPPMessageHeader#VERSION_524_1_B_1} or
     * {@link SPPMessageHeader#VERSION_524_1_W_2}.
     * @throws MALException If the value is neither.
     */
    static int secondaryHeaderVersion(final Map properties) throws MALException {
        final Object value = (properties != null)
                ? properties.get(SECONDARY_HEADER_VERSION_PROPERTY) : null;
        if (value == null || value.toString().trim().isEmpty()) {
            return SPPMessageHeader.VERSION_524_1_B_1;
        }
        switch (value.toString().trim()) {
            case "0":
                return SPPMessageHeader.VERSION_524_1_B_1;
            case "1":
                return SPPMessageHeader.VERSION_524_1_W_2;
            default:
                throw new MALException("Invalid value of " + SECONDARY_HEADER_VERSION_PROPERTY
                        + ": " + value + " (0 for CCSDS 524.1-B-1, 1 for CCSDS 524.1-W-2)");
        }
    }

    /**
     * @return The secondary header layout of the packets sent, by its Version
     * Number.
     */
    int secondaryHeaderVersion() {
        return secondaryHeaderVersion;
    }

    @Override
    public String protocolDelimiter() {
        return protocolDelim;
    }

    @Override
    public char serviceDelimiter() {
        return serviceDelim;
    }

    @Override
    public char routingDelimiter() {
        return routingDelim;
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
        synchronized (this) {
            chainChannels = new PeerChannels(transportContext, linkLayer.createLinkDriver(),
                    chainSettings, this::decodeReceived);
        }
    }

    @Override
    public String address() throws MALException {
        return linkLayer.address();
    }

    @Override
    public void start() throws MALException {
        final PeerChannels channels;
        synchronized (this) {
            channels = chainChannels;
        }
        channels.start();
        LOGGER.log(Level.INFO, "SPP transport using transport chains ({0})", chainSettings.describe());
    }

    @Override
    public void close() throws MALException {
        final PeerChannels channels;
        synchronized (this) {
            channels = chainChannels;
            chainChannels = null;
        }
        if (channels != null) {
            channels.close();
        }
    }

    @Override
    public ChainChannel connect(final MALMessageHeader msgHeader,
            final String remoteRootURI) throws MALException {
        final PeerChannels channels = chainChannels;
        if (channels == null) {
            throw new MALException("The SPP transport is not open");
        }
        return channels.connect(remoteRootURI);
    }

    /**
     * Decodes a received Space Packet for the inbound chain: a packet that
     * cannot be decoded is logged and dropped.
     */
    private TransportMessage decodeReceived(final byte[] packet, final Link source) {
        try {
            return decodePacket(packet, source);
        } catch (MALException | RuntimeException ex) {
            UnreadableMessageLog.log(null, "its Space Packet", ex);
            return null;
        }
    }

    /**
     * Decodes a received Space Packet. A segment is held until its message is
     * complete.
     *
     * @param packet The packet.
     * @param source The link it arrived on.
     * @return The message, or null if the packet does not complete one, or if
     * its body cannot be decoded (an error is then returned to the sender).
     * @throws MALException If the packet cannot be decoded.
     */
    public TransportMessage decodePacket(final byte[] packet, final Link source)
            throws MALException {
        final int sequenceFlags = (packet[2] & 0xC0) >> 6;
        final int primaryApid = ByteBuffer.wrap(packet).getShort(0) & 0x7FF;
        return internalCreateMessage(apidQualifierOf(source), primaryApid, sequenceFlags, packet);
    }

    /**
     * Returns the APID qualifier of the packets received on a link: the link
     * layer's, by default the configured qualifier
     * ({@value #APID_QUALIFIER_PROPERTY}).
     *
     * @param source The link.
     * @return The qualifier.
     */
    private int apidQualifierOf(final Link source) {
        return linkLayer.apidQualifierOf(source, defaultApidQualifier);
    }

    /**
     * Splits a frame of back-to-back Space Packets into its packets, each
     * delimited by the length in its primary header. For a link driver that
     * sends packets one at a time.
     *
     * @param frame The frame; its position is not changed.
     * @return The packets, as views of the frame.
     * @throws MALException If the frame does not end on a packet boundary.
     */
    public static List<ByteBuffer> packets(final ByteBuffer frame) throws MALException {
        final List<ByteBuffer> packets = new ArrayList<>();
        int index = frame.position();
        while (index < frame.limit()) {
            if (frame.limit() - index < 6) {
                throw new MALException("Truncated Space Packet primary header");
            }
            final int length = (frame.getShort(index + 4) & 0xFFFF) + 7;
            if (frame.limit() - index < length) {
                throw new MALException("Truncated Space Packet");
            }
            final ByteBuffer packet = frame.duplicate();
            packet.position(index).limit(index + length);
            packets.add(packet.slice());
            index += length;
        }
        return packets;
    }

    @Override
    public String localName(final String localName, final java.util.Map properties) {
        StringBuilder buf = new StringBuilder();

        int a = defaultApid;
        int aq = defaultApidQualifier;

        // decode configuration
        if (properties != null) {
            if (properties.containsKey(APID_PROPERTY)) {
                a = Integer.parseInt(properties.get(APID_PROPERTY).toString());
            }
            if (properties.containsKey(APID_QUALIFIER_PROPERTY)) {
                aq = Integer.parseInt(properties.get(APID_QUALIFIER_PROPERTY).toString());
            }
        }

        buf.append(aq);
        buf.append('/');
        buf.append(a);

        if ((properties == null)
                || !properties.containsKey(APPEND_ID_TO_URI)
                || Boolean.parseBoolean(properties.get(APPEND_ID_TO_URI).toString())) {
            buf.append('/');
            buf.append(Math.abs((byte) getNextSubId(aq, a)));
        }

        return linkLayer.routingName(buf.toString());
    }

    private int getNextSubId(long qualifier, int apid) {
        return (byte) uniqueIdGenerator.getAndIncrement();
    }

    @Override
    public String routingPart(final TransportAddressing addressing, final String uriValue) {
        final int iFirst = uriValue.indexOf(protocolDelim) + 1;
        return linkLayer.routingPart(uriValue, uriValue.substring(iFirst));
    }

    @Override
    public MessageFactory messageFactory(final TransportContext transportContext,
            final String localName, final String routingName, final Map properties) {
        return new SPPMessageFactory(headerFactory(transportContext), defaultConfiguration,
                defaultApidQualifier, uriRep, ssc, secondaryHeaderVersion, properties);
    }

    /**
     * Encodes a message into its Space Packets, back to back: one packet, or
     * the segments of a segmented message, each with its own source sequence
     * count.
     */
    @Override
    public byte[] encode(final String destinationRootURI,
            final String destinationURI, final String targetURI,
            final TransportMessage msg) throws Exception {
        return msg.internalEncodeByteMessage();
    }

    private TransportMessage internalCreateMessage(final int apidQualifier, final int apid,
            int sequenceFlags, final byte[] packet) throws MALException {
        if (sequenceFlags == 3) {
            if (packet.length > chainSettings.maxMessageBytes()) {
                LOGGER.log(Level.WARNING, "Refused a message of " + packet.length
                        + " bytes: the maximum is " + chainSettings.maxMessageBytes());
                return null;
            }
            SPPConfiguration configuration
                    = apidConfigurations.get(new QualifiedApid(apidQualifier, apid));
            if (configuration == null) {
                configuration = defaultConfiguration;
            }

            final MALElementStreamFactory hdrStreamFactory = headerFactory(context);
            MALElementStreamFactory localBodyStreamFactory = hdrStreamFactory;
            if (!configuration.isFixedBody()) {
                localBodyStreamFactory = context.getStreamFactory();
            }

            // need to decode in two stages, first message header
            SPPMessage dummyMessage = internalDecodeMessageHeader(apidQualifier, apid, packet);

            // now the body, which starts after the headers
            try {
                final int headerLength = internalDecodeHeaderLength(apidQualifier, apid, packet);
                final ByteArrayInputStream bais = new ByteArrayInputStream(packet,
                        headerLength, packet.length - headerLength);
                final MALElementInputStream enc = localBodyStreamFactory.createInputStream(bais);
                LazyMessageBody lazyBody = LazyMessageBody.createMessageBody(dummyMessage.getHeader(), localBodyStreamFactory, enc);

                return new SPPMessage(hdrStreamFactory, configuration, null,
                        (MALMessageHeader) dummyMessage.getHeader(), lazyBody, localBodyStreamFactory,
                        context.getProperties());
            } catch (MALException ex) {
                context.returnError(dummyMessage.getHeader(),
                        MALHelper.INTERNAL_ERROR_NUMBER,
                        "The message body could not be decoded. The message will be discarded!");

                return null;
            }
        } else {
            // find packet segment handler
            final Long transactionId = SPPMessageHeader.transactionIdOf(packet);
            final QualifiedApid qAPID = new QualifiedApid(apidQualifier, apid);
            final byte[] sppRaw;

            // One lock for all reassembly state: segments of one message may
            // arrive on different receiving threads.
            synchronized (segmentHandlers) {
                Map<Long, SPPSegmentsHandler> map = segmentHandlers.get(qAPID);

                if (map == null) {
                    map = new HashMap<>();
                    segmentHandlers.put(qAPID, map);
                }

                SPPSegmentsHandler segmentHandler = map.get(transactionId);

                if (segmentHandler == null) {
                    segmentHandler = new SPPSegmentsHandler(
                            p -> internalDecodeHeaderLength(apidQualifier, apid, p),
                            p -> segmentIndexOf(apidQualifier, apid, p),
                            reassemblyTimeoutNanos, chainSettings.maxMessageBytes());
                    map.put(transactionId, segmentHandler);
                }

                final long now = System.nanoTime();
                segmentHandler.addSegment(sequenceFlags, packet, now);
                sppRaw = segmentHandler.getNextMessage();

                if (segmentHandler.isEmpty()) {
                    map.remove(transactionId);
                }

                // We don't remove the map from the segmentHandlers because we are not expecting
                // to have a big number of different consumers connected. Removing it and
                // re-adding it from/to the map every time we have a new message would
                // make things go slower. The map won't grow like crazy, no worries...
                discardExpiredMessages(now);
            }

            if (sppRaw != null) {
                TransportMessage msg = internalCreateMessage(apidQualifier, apid, 3, sppRaw);
                LOGGER.log(Level.FINE, "Decoded SPP segmented message: {0}", msg.getHeader());
                return msg;
            }

            return null;
        }
    }

    /**
     * Discards, at most once a second, the segmented messages of every
     * transaction that are older than the reassembly timeout, so that a
     * transaction whose last segments never arrive does not hold memory.
     * Called with the {@code segmentHandlers} lock held.
     *
     * @param now The current {@link System#nanoTime()}.
     */
    private void discardExpiredMessages(final long now) {
        if (reassemblyTimeoutNanos <= 0 || now - lastExpirySweepNanos < EXPIRY_SWEEP_INTERVAL_NANOS) {
            return;
        }
        lastExpirySweepNanos = now;
        for (final Map<Long, SPPSegmentsHandler> map : segmentHandlers.values()) {
            map.values().removeIf(handler -> handler.expire(now));
        }
    }

    /**
     * Returns the length of the headers of a Space Packet received on an APID.
     *
     * @param apidQualifier The APID qualifier.
     * @param apid The APID.
     * @param packet The Space Packet.
     * @return The offset of the packet's body part.
     * @throws MALException If the header cannot be decoded.
     */
    private int internalDecodeHeaderLength(final int apidQualifier, final int apid,
            final byte[] packet) throws MALException {
        SPPConfiguration configuration = apidConfigurations.get(new QualifiedApid(apidQualifier, apid));
        if (configuration == null) {
            configuration = defaultConfiguration;
        }
        return SPPMessageHeader.encodedLength(headerFactory(context), configuration,
                apidQualifier, uriRep, packet);
    }

    /**
     * Returns the Segment Counter of a segmented Space Packet received on an
     * APID: at its fixed offset in the layout of CCSDS 524.1-B-1, and after the
     * timestamp, whose length the time code format sets, in the layout of
     * CCSDS 524.1-W-2.
     *
     * @param apidQualifier The APID qualifier.
     * @param apid The APID.
     * @param packet The Space Packet.
     * @return The Segment Counter.
     * @throws MALException If the header cannot be decoded.
     */
    private long segmentIndexOf(final int apidQualifier, final int apid, final byte[] packet)
            throws MALException {
        if (SPPMessageHeader.versionOf(packet) == SPPMessageHeader.VERSION_524_1_B_1) {
            return ByteBuffer.wrap(packet).getInt(SPPMessageHeader.segmentCounterOffsetB1(packet))
                    & 0xFFFFFFFFL;
        }
        return decodeHeader(apidQualifier, apid, packet).getSegmentCounter();
    }

    /**
     * Decodes the headers of a Space Packet received on an APID.
     *
     * @param apidQualifier The APID qualifier.
     * @param apid The APID.
     * @param packet The Space Packet.
     * @return The header.
     * @throws MALException If the header cannot be decoded.
     */
    SPPMessageHeader decodeHeader(final int apidQualifier, final int apid, final byte[] packet)
            throws MALException {
        SPPConfiguration configuration = apidConfigurations.get(new QualifiedApid(apidQualifier, apid));
        if (configuration == null) {
            configuration = defaultConfiguration;
        }
        final MALElementStreamFactory hdrStreamFactory = headerFactory(context);
        final MALElementInputStream enc = hdrStreamFactory.createInputStream(
                new ByteArrayInputStream(packet));
        return (SPPMessageHeader) enc.readHeader(new SPPMessageHeader(hdrStreamFactory,
                configuration, null, apidQualifier, uriRep, null));
    }

    /**
     * Reads a time property in milliseconds: the default when it is not set or
     * blank.
     *
     * @param properties The transport properties, or null.
     * @param name The property name.
     * @param dflt The default value.
     * @return The value in milliseconds.
     * @throws MALException If the property is not a whole number.
     */
    static long millisProperty(final Map properties, final String name, final long dflt)
            throws MALException {
        final Object value = (properties != null) ? properties.get(name) : null;
        if (value == null || value.toString().trim().isEmpty()) {
            return dflt;
        }
        try {
            return Long.parseLong(value.toString().trim());
        } catch (NumberFormatException ex) {
            throw new MALException("Invalid value of " + name
                    + ": " + value + " (a number of milliseconds is expected)", ex);
        }
    }

    @Override
    public long resultTimeoutMillis(final long deliveryTimeoutMillis) {
        return resultTimeoutMillis;
    }

    /**
     * @return The time a send waits for its packets to be written, in
     * milliseconds; zero or less waits without limit.
     */
    long resultTimeoutMillis() {
        return resultTimeoutMillis;
    }

    private SPPMessage internalDecodeMessageHeader(final int apidQualifier,
            final int apid, final byte[] packet) throws MALException {
        SPPConfiguration configuration = apidConfigurations.get(new QualifiedApid(apidQualifier, apid));
        if (configuration == null) {
            configuration = defaultConfiguration;
        }

        // need to decode in two stages, first message header
        final MALElementStreamFactory hdrStreamFactory = headerFactory(context);
        final ByteArrayInputStream bais = new ByteArrayInputStream(packet);
        final MALElementInputStream enc = hdrStreamFactory.createInputStream(bais);

        SPPMessageHeader header = new SPPMessageHeader(hdrStreamFactory, configuration, null, apidQualifier, uriRep, ssc);
        header = (SPPMessageHeader) enc.readHeader(header);
        LazyMessageBody lazyBody = LazyMessageBody.createMessageBody(header, hdrStreamFactory, enc);

        return new SPPMessage(hdrStreamFactory, configuration, null,
                (MALMessageHeader) header, lazyBody, hdrStreamFactory, context.getProperties());
    }

    /**
     * @return The stream factory of message headers: the one configured for
     * them, or the transport's own.
     */
    private MALElementStreamFactory headerFactory(final TransportContext transportContext) {
        return (configuredHeaderFactory != null) ? configuredHeaderFactory
                : transportContext.getStreamFactory();
    }

    /**
     * An APID with its qualifier, the key of the per-APID state.
     */
    private static final class QualifiedApid {

        private final int apidQualifier;
        private final int apid;

        QualifiedApid(int apidQualifier, int apid) {
            this.apidQualifier = apidQualifier;
            this.apid = apid;
        }

        @Override
        public int hashCode() {
            int hash = 3;
            hash = 29 * hash + this.apidQualifier;
            hash = 29 * hash + this.apid;
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (obj == null) {
                return false;
            }
            if (getClass() != obj.getClass()) {
                return false;
            }
            final QualifiedApid other = (QualifiedApid) obj;
            if (this.apidQualifier != other.apidQualifier) {
                return false;
            }
            return this.apid == other.apid;
        }
    }
}

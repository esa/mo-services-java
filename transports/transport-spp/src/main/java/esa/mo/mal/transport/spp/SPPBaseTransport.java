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

import esa.mo.mal.transport.gen.Endpoint;
import esa.mo.mal.transport.gen.GENMessage;
import esa.mo.mal.transport.gen.Transport;
import esa.mo.mal.transport.gen.body.LazyMessageBody;
import esa.mo.mal.transport.gen.sending.OutgoingMessageHolder;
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
import org.ccsds.moims.mo.mal.transport.MALTransportFactory;

public abstract class SPPBaseTransport<I> extends Transport<I, List<ByteBuffer>> {

    /**
     * Logger
     */
    public static final java.util.logging.Logger LOGGER = Logger.getLogger(
            "org.ccsds.moims.mo.mal.transport.spp");

    public static final String ENCODE_BODY_FIXED = "org.ccsds.moims.mo.malspp.isFixedBody";
    public static final String IS_TC_PACKET_PROPERTY = "org.ccsds.moims.mo.malspp.isTcPacket";
    public static final String SEGMENT_MAX_SIZE_PROPERTY = "org.ccsds.moims.mo.malspp.segmentMaxSize";
    public static final String APID_QUALIFIER_PROPERTY = "org.ccsds.moims.mo.malspp.apidQualifier";
    public static final String APID_PROPERTY = "org.ccsds.moims.mo.malspp.apid";
    public static final String APPEND_ID_TO_URI = "org.ccsds.moims.mo.malspp.appendIdToUri";
    public static final String AUTHENTICATION_ID_FLAG
            = "org.ccsds.moims.mo.malspp.authenticationIdFlag";
    public static final String DOMAIN_FLAG = "org.ccsds.moims.mo.malspp.domainFlag";
    public static final String NETWORK_ZONE_FLAG = "org.ccsds.moims.mo.malspp.networkZoneFlag";
    public static final String PRIORITY_FLAG = "org.ccsds.moims.mo.malspp.priorityFlag";
    public static final String SESSION_NAME_FLAG = "org.ccsds.moims.mo.malspp.sessionNameFlag";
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

    protected final SPPConfiguration defaultConfiguration;
    protected final SPPURIRepresentation uriRep;
    protected final SPPSourceSequenceCounterSimple ssc;
    protected final int defaultApidQualifier;
    protected final int defaultApid;
    protected final Map<QualifiedApid, SPPConfiguration> apidConfigurations = new HashMap<>();
    protected final Map<QualifiedApid, Map<Long, SPPSegmentsHandler>> segmentHandlers = new HashMap<>();
    /**
     * The stream factory used for encoding and decoding message headers.
     */
    private final MALElementStreamFactory hdrStreamFactory;
    private final AtomicInteger uniqueIdGenerator = new AtomicInteger(0);
    private final long reassemblyTimeoutNanos;
    private final long resultTimeoutMillis;
    private long lastExpirySweepNanos = System.nanoTime();

    /*
   * Constructor.
   *
   * @param protocol The protocol string.
   * @param factory The factory that created us.
   * @param properties The QoS properties.
   * @throws MALException On error.
     */
    public SPPBaseTransport(SPPConfiguration configuration, SPPURIRepresentation uriRep,
            SPPSourceSequenceCounterSimple ssc, String protocol, String protocolDelim,
            char serviceDelim, char routingDelim, boolean supportsRouting,
            MALTransportFactory factory, Map properties) throws MALException {
        super(protocol, protocolDelim, serviceDelim, routingDelim,
                supportsRouting, properties);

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

        MALElementStreamFactory lsf = super.getStreamFactory();

        try {
            lsf = MALElementStreamFactory.newFactory("malspp_header", properties);
        } catch (MALException ex) {
            // body and header should be the same encoder then
            LOGGER.info("No separate stream encoder configured for SPP header");
        }

        hdrStreamFactory = lsf;
    }

    @Override
    public MALBrokerBinding createBroker(final String localName,
            final Blob authenticationId, final QoSLevel[] expectedQos,
            final UInteger priorityLevelNumber, final Map defaultQoSProperties)
            throws MALException {
        // not support by SPP transport
        return null;
    }

    @Override
    public MALBrokerBinding createBroker(final MALEndpoint endpoint,
            final Blob authenticationId, final QoSLevel[] qosLevels,
            final UInteger priorities, final Map properties)
            throws MALException {
        // not support by SPP transport
        return null;
    }

    @Override
    public boolean isSupportedInteractionType(final InteractionType type) {
        // Supports all IPs except Pub Sub
        return InteractionType.PUBSUB.getValue() != type.getValue();
    }

    @Override
    public boolean isSupportedQoSLevel(final QoSLevel qos) {
        // The transport only supports BESTEFFORT in reality but
        // this is only a test transport so we say it supports all
        return true;
    }

    @Override
    protected String getLocalName(String localName, final java.util.Map properties) {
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

        return buf.toString();
    }

    private int getNextSubId(long qualifier, int apid) {
        return (byte) uniqueIdGenerator.getAndIncrement();
    }

    @Override
    public String getRoutingPart(String uriValue) {
        int iFirst = uriValue.indexOf(addressing.getProtocolDelim()) + 1;

        return uriValue.substring(iFirst);
    }

    @Override
    protected Endpoint internalCreateEndpoint(final String localName,
            final String routingName, final Map properties, NamedValueList supplements) throws MALException {
        return new SPPEndpoint(this, defaultConfiguration, defaultApidQualifier,
                uriRep, ssc, localName, routingName,
                addressing.getUriBase() + routingName, properties, supplements);
    }

    @Override
    protected OutgoingMessageHolder<List<ByteBuffer>> encodeMessage(
            final String destinationRootURI,
            final String destinationURI,
            final Object multiSendHandle,
            final boolean lastForHandle,
            final String targetURI,
            final GENMessage msg) throws Exception {
        byte[] buf = msg.internalEncodeByteMessage();

        int sequenceFlags = (buf[2] & 0xC0) >> 6;

        List<ByteBuffer> encodedMessage = new ArrayList<>();

        if (3 == sequenceFlags) {
            encodedMessage.add(ByteBuffer.wrap(buf));
        } else {
            ByteBuffer buffer = ByteBuffer.wrap(buf);
            int index = 0;
            while ((buf.length - index) > 0) {
                short shortVal = buffer.getShort(index + 4);
                int bodyLength = shortVal >= 0 ? shortVal : 0x10000 + shortVal;
                bodyLength += 7;

                encodedMessage.add(ByteBuffer.wrap(buf, index, bodyLength));
                index += bodyLength;
            }
        }

        return new OutgoingMessageHolder<List<ByteBuffer>>(resultTimeoutMillis,
                TimeUnit.MILLISECONDS,
                destinationRootURI,
                destinationURI,
                multiSendHandle,
                lastForHandle,
                msg,
                encodedMessage);
    }

    protected GENMessage internalCreateMessage(final int apidQualifier, final int apid,
            int sequenceFlags, final byte[] packet) throws MALException {
        if (sequenceFlags == 3) {
            SPPConfiguration configuration
                    = apidConfigurations.get(new QualifiedApid(apidQualifier, apid));
            if (configuration == null) {
                configuration = defaultConfiguration;
            }

            MALElementStreamFactory localBodyStreamFactory = hdrStreamFactory;
            if (!configuration.isFixedBody()) {
                localBodyStreamFactory = getStreamFactory();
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
                        (MALMessageHeader) dummyMessage.getHeader(), lazyBody, localBodyStreamFactory, qosProperties);
            } catch (MALException ex) {
                returnErrorMessage(dummyMessage.getHeader(),
                        MALHelper.INTERNAL_ERROR_NUMBER,
                        "The message body could not be decoded. The message will be discarded!");

                return null;
            }
        } else {
            // find packet segment handler
            final Long transactionId = ByteBuffer.wrap(packet).getLong(18);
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
                            reassemblyTimeoutNanos);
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
                GENMessage msg = internalCreateMessage(apidQualifier, apid, 3, sppRaw);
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
    protected int internalDecodeHeaderLength(final int apidQualifier, final int apid,
            final byte[] packet) throws MALException {
        SPPConfiguration configuration = apidConfigurations.get(new QualifiedApid(apidQualifier, apid));
        if (configuration == null) {
            configuration = defaultConfiguration;
        }
        return SPPMessageHeader.encodedLength(hdrStreamFactory, configuration,
                apidQualifier, uriRep, packet);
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

    /**
     * @return The time a send waits for its packets to be written, in
     * milliseconds; zero or less waits without limit.
     */
    long resultTimeoutMillis() {
        return resultTimeoutMillis;
    }

    protected SPPMessage internalDecodeMessageHeader(final int apidQualifier,
            final int apid, final byte[] packet) throws MALException {
        SPPConfiguration configuration = apidConfigurations.get(new QualifiedApid(apidQualifier, apid));
        if (configuration == null) {
            configuration = defaultConfiguration;
        }

        // need to decode in two stages, first message header
        final ByteArrayInputStream bais = new ByteArrayInputStream(packet);
        final MALElementInputStream enc = hdrStreamFactory.createInputStream(bais);

        SPPMessageHeader header = new SPPMessageHeader(hdrStreamFactory, configuration, null, apidQualifier, uriRep, ssc);
        header = (SPPMessageHeader) enc.readHeader(header);
        LazyMessageBody lazyBody = LazyMessageBody.createMessageBody(header, hdrStreamFactory, enc);

        return new SPPMessage(hdrStreamFactory, configuration, null,
                (MALMessageHeader) header, lazyBody, hdrStreamFactory, qosProperties);
    }

    protected MALElementStreamFactory getHeaderStreamFactory() {
        return hdrStreamFactory;
    }

    public static class QualifiedApid {

        public final int apidQualifier;
        public final int apid;

        public QualifiedApid(int apidQualifier, int apid) {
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

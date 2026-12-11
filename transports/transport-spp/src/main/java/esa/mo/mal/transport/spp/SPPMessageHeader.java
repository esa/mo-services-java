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

import esa.mo.mal.encoder.binary.fixed.FixedBinaryDecoder;
import esa.mo.mal.encoder.binary.fixed.FixedBinaryEncoder;
import esa.mo.mal.encoder.binary.variable.VariableBinaryDecoder;
import esa.mo.mal.encoder.binary.variable.VariableBinaryEncoder;
import static esa.mo.mal.transport.spp.SPPBinding.LOGGER;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.util.Date;
import java.util.logging.Level;
import org.ccsds.moims.mo.mal.MALDecoder;
import org.ccsds.moims.mo.mal.MALEncoder;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALInvokeOperation;
import org.ccsds.moims.mo.mal.MALProgressOperation;
import org.ccsds.moims.mo.mal.MALPubSubOperation;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MALSubmitOperation;
import org.ccsds.moims.mo.mal.encoding.Decoder;
import org.ccsds.moims.mo.mal.encoding.MALElementInputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.*;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;

/**
 * An implementation of the message header interface for SPP.
 *
 * <p>
 * Two secondary header layouts are supported, identified on the wire by the
 * Version Number in the first three bits of the secondary header:
 * <ul>
 * <li>{@link #VERSION_524_1_B_1} ('000'), CCSDS 524.1-B-1: the default for
 * sending. It has no field for the MAL header supplements, which are not
 * sent.</li>
 * <li>{@link #VERSION_524_1_W_2} ('001'), CCSDS 524.1-W-2 (draft 0.1):
 * carries the supplements. Its fields are encoded as in {@link SPPDraftEncoding}
 * (VARINT_SUPPORTED false, no Identifier dictionary). The From and To fields
 * are always sent; on receipt, a field left out is deduced from the APID and
 * Packet Type for the end that the APID identifies (the source of
 * telemetry, the destination of a telecommand), and is null for the other
 * end. The timestamp is always present; a header without one is sent with the
 * time of encoding.</li>
 * </ul>
 * A received packet is decoded in the layout its Version Number identifies.
 */
public class SPPMessageHeader extends MALMessageHeader {

    /**
     * The Version Number of the secondary header of CCSDS 524.1-B-1.
     */
    public static final int VERSION_524_1_B_1 = 0;
    /**
     * The Version Number of the secondary header of CCSDS 524.1-W-2 (draft
     * 0.1), which carries the MAL header supplements.
     */
    public static final int VERSION_524_1_W_2 = 1;
    private static final int DRAFT_IS_ERROR_FLAG = 0x80;
    private static final int DRAFT_FROM_FLAG = 0x40;
    private static final int DRAFT_TO_FLAG = 0x20;
    private static final int DRAFT_SUPPLEMENTS_FLAG = 0x10;
    private static final int DRAFT_AUTHENTICATION_ID_FLAG = 0x08;
    private static final int UNSEGMENTED = 0xC000;

    private final Boolean forceTC;
    private final int primaryApidQualifier;
    private final SPPConfiguration configuration;
    private final SPPURIRepresentation uriRepresentation;
    private final SPPSourceSequenceCounter ssCounter;
    private final MALElementStreamFactory secondaryFactory;
    private short ssc = -1;
    private int segmentFlags = 0x0000C000;
    private long segmentCounter = 0;
    private boolean takeSourceSequenceCount = true;
    private int version = VERSION_524_1_B_1;
    /**
     * The octets after the segment counter in the last encoding in the
     * layout of CCSDS 524.1-W-2.
     */
    private int encodedTailLength;

    /**
     * Constructor.
     *
     * @param secondaryDecoder The secondary stream factory to encode.
     * @param configuration The SPP configuration to use for this message header
     * @param forceTC Should the SPP TC field value be forced. Used in TC to TC
     * situations.
     * @param primaryApidQualifier The APID qualifier to use for the one that
     * will be missing from the encoded packet
     * @param uriRep Interface used to convert from URI to SPP APID etc
     * @param ssCounter Interface used to get the SPP source sequence count
     *
     */
    public SPPMessageHeader(final MALElementStreamFactory secondaryDecoder,
            SPPConfiguration configuration, Boolean forceTC, int primaryApidQualifier,
            SPPURIRepresentation uriRep, SPPSourceSequenceCounter ssCounter) {
        this.secondaryFactory = secondaryDecoder;
        this.forceTC = forceTC;
        this.configuration = configuration;
        this.primaryApidQualifier = primaryApidQualifier;
        this.uriRepresentation = uriRep;
        this.ssCounter = ssCounter;
    }

    /**
     * Constructor.
     *
     * @param secondaryDecoder The secondary stream factory to encode.
     * @param configuration The SPP configuration object.
     * @param forceTC Should the SPP TC field value be forced. Used in TC to TC
     * situations.
     * @param primaryApidQualifier The APID qualifier to use for the one that
     * will be missing from the encoded packet
     * @param uriRep Interface used to convert from URI to SPP APID etc
     * @param ssCounter Interface used to get the SPP source sequence count
     * @param uriFrom URI of the message source
     * @param authenticationId Authentication identifier of the message
     * @param uriTo URI of the message destination
     * @param timestamp Timestamp of the message
     * @param interactionType Interaction type of the operation
     * @param interactionStage Interaction stage of the interaction
     * @param transactionId Transaction identifier of the interaction, may be
     * null.
     * @param serviceArea Area number of the service
     * @param service Service number
     * @param operation Operation number
     * @param serviceVersion Service version number
     * @param isErrorMessage Flag indicating if the message conveys an error
     * @param supplements The supplements
     */
    public SPPMessageHeader(final MALElementStreamFactory secondaryDecoder,
            SPPConfiguration configuration, Boolean forceTC, int primaryApidQualifier,
            SPPURIRepresentation uriRep, SPPSourceSequenceCounter ssCounter, Identifier uriFrom,
            Blob authenticationId, Identifier uriTo, Time timestamp,
            InteractionType interactionType, UOctet interactionStage, Long transactionId,
            UShort serviceArea, UShort service, UShort operation, UOctet serviceVersion,
            Boolean isErrorMessage, NamedValueList supplements) {
        super(uriFrom, authenticationId, uriTo, timestamp, interactionType,
                interactionStage, transactionId, serviceArea, service,
                operation, serviceVersion, isErrorMessage, supplements);

        this.secondaryFactory = secondaryDecoder;
        this.forceTC = forceTC;
        this.configuration = configuration;
        this.primaryApidQualifier = primaryApidQualifier;
        this.uriRepresentation = uriRep;
        this.ssCounter = ssCounter;
    }

    /**
     * @return The Version Number of the secondary header layout:
     * {@link #VERSION_524_1_B_1} or {@link #VERSION_524_1_W_2}.
     */
    public int getVersion() {
        return version;
    }

    /**
     * Sets the secondary header layout in which the header is encoded.
     *
     * @param version {@link #VERSION_524_1_B_1} or {@link #VERSION_524_1_W_2}.
     */
    void setVersion(final int version) {
        this.version = version;
    }

    @Override
    public void encode(final MALEncoder encoder) throws MALException {
        if (version == VERSION_524_1_W_2) {
            encodeDraft(encoder);
            return;
        }
        short pktType = getPacketType();
        short primaryApid;
        int secondaryApidQualifier;
        short secondaryApid;

        if (pktType == 0) {
            //TM
            primaryApid = uriRepresentation.getApid(from);
            secondaryApidQualifier = uriRepresentation.getQualifier(to);
            secondaryApid = uriRepresentation.getApid(to);
        } else {
            // TC
            primaryApid = uriRepresentation.getApid(to);
            secondaryApidQualifier = uriRepresentation.getQualifier(from);
            secondaryApid = uriRepresentation.getApid(from);
        }

        encodePrimaryHeader(encoder, pktType, primaryApid);

        // MAL SPP Header
        encoder.encodeUOctet(new UOctet(getSDUType(interactionType, interactionStage)));
        encoder.encodeUShort(serviceArea);
        encoder.encodeUShort(service);
        encoder.encodeUShort(operation);
        encoder.encodeUOctet(areaVersion);
        encoder.encodeUShort(new UShort(
                getErrorFlag(isErrorMessage) | getQoSLevelBits() | getSessionBits() | secondaryApid));
        encoder.encodeUShort(new UShort(secondaryApidQualifier));
        encoder.encodeLong(transactionId);

        boolean hasFromSubId = uriRepresentation.hasSubId(from);
        boolean hasToSubId = uriRepresentation.hasSubId(to);

        encoder.encodeUOctet(new UOctet((short) configuration.getFlags(hasFromSubId, hasToSubId)));

        if (configuration.isSrcSubId() && hasFromSubId) {
            encoder.encodeUOctet(new UOctet(uriRepresentation.getSubId(from)));
        }

        if (configuration.isDstSubId() && hasToSubId) {
            encoder.encodeUOctet(new UOctet(uriRepresentation.getSubId(to)));
        }

        if (0xC000 != segmentFlags) {
            encoder.encodeUInteger(new UInteger(0));
        }

        // nasty hack for now
        MALEncoder usurperEncoder = encoder;
        if (!configuration.isFixedBody()) {
            FixedBinaryEncoder fixedEncoder = (FixedBinaryEncoder) encoder;
            usurperEncoder = new VariableBinaryEncoder(fixedEncoder.getStreamHolder().getOutputStream(),
                    fixedEncoder.getTimeHandler());
        }

        /*
        if (configuration.isPriority()) {
            usurperEncoder.encodeUInteger(priority);
        }
         */
        if (configuration.isTimestamp()) {
            usurperEncoder.encodeTime(timestamp);
        }

        /*
        if (configuration.isNetwork()) {
            usurperEncoder.encodeIdentifier(networkZone);
        }

        if (configuration.isSession()) {
            usurperEncoder.encodeIdentifier(sessionName);
        }

        if (configuration.isDomain()) {
            usurperEncoder.encodeElement(domain);
        }
         */
        if (configuration.isAuth()) {
            usurperEncoder.encodeBlob(authenticationId);
        }
    }

    /**
     * Encodes the CCSDS primary header, taking the source sequence count.
     */
    private void encodePrimaryHeader(final MALEncoder encoder, final short pktType,
            final short primaryApid) throws MALException {
        encoder.encodeUShort(new UShort(pktType | 0x00000800 | primaryApid));
        int lssc = 0;
        if (null != ssCounter && takeSourceSequenceCount) {
            lssc = ssCounter.getNextSourceSequenceCount();
            ssc = (short) lssc;
        }
        encoder.encodeUShort(new UShort(segmentFlags | lssc));
        encoder.encodeUShort(new UShort(0));
    }

    /**
     * Encodes the header in the layout of CCSDS 524.1-W-2: the primary header,
     * then Version Number and SDU Type, Service Area, Service, Operation, Area
     * Version, Transaction Id, the flags octet (Is Error Message, From Flag, To
     * Flag, Supplements Flag, Authentication Id Flag, three spare bits),
     * Timestamp, Segment Counter (if segmented), From, To, Supplements and
     * Authentication Id (each if flagged).
     */
    private void encodeDraft(final MALEncoder encoder) throws MALException {
        final short pktType = getPacketType();
        encodePrimaryHeader(encoder, pktType,
                uriRepresentation.getApid((pktType == 0) ? from : to));

        final SPPDraftEncoding.Writer out = new SPPDraftEncoding.Writer(encoder);
        out.u8((VERSION_524_1_W_2 << 5) | getSDUType(interactionType, interactionStage));
        out.u16(serviceArea.getValue());
        out.u16(service.getValue());
        out.u16(operation.getValue());
        out.u8(areaVersion.getValue());
        out.u64((transactionId != null) ? transactionId : 0L);

        final boolean hasSupplements = (supplements != null) && !supplements.isEmpty();
        final boolean hasAuthenticationId = (authenticationId != null)
                && (authenticationId.getLength() > 0);
        int flags = Boolean.TRUE.equals(isErrorMessage) ? DRAFT_IS_ERROR_FLAG : 0;
        flags |= (from != null) ? DRAFT_FROM_FLAG : 0;
        flags |= (to != null) ? DRAFT_TO_FLAG : 0;
        flags |= hasSupplements ? DRAFT_SUPPLEMENTS_FLAG : 0;
        flags |= hasAuthenticationId ? DRAFT_AUTHENTICATION_ID_FLAG : 0;
        out.u8(flags);

        encoder.encodeTime((timestamp != null) ? timestamp : Time.now());
        if (UNSEGMENTED != segmentFlags) {
            out.u32(segmentCounter);
        }

        final int beforeTail = out.count();
        if (from != null) {
            out.identifier(from);
        }
        if (to != null) {
            out.identifier(to);
        }
        if (hasSupplements) {
            out.supplements(supplements);
        }
        if (hasAuthenticationId) {
            out.blob(authenticationId);
        }
        encodedTailLength = out.count() - beforeTail;
    }

    /**
     * Returns the offset of the Segment Counter in an encoding of this header,
     * the last one made.
     *
     * @param encoded The encoded segmented header.
     * @return The offset of the Segment Counter.
     */
    int segmentCounterOffset(final byte[] encoded) {
        if (version == VERSION_524_1_W_2) {
            return encoded.length - encodedTailLength - 4;
        }
        return segmentCounterOffsetB1(encoded);
    }

    /**
     * Returns the offset of the Segment Counter of a segmented Space Packet in
     * the layout of CCSDS 524.1-B-1: after the flags octet and the source and
     * destination identifiers that it announces.
     *
     * @param packet The packet.
     * @return The offset of the Segment Counter.
     */
    static int segmentCounterOffsetB1(final byte[] packet) {
        int extra = (packet[26] & 0x80) != 0 ? 1 : 0;
        extra += (packet[26] & 0x40) != 0 ? 1 : 0;
        return 27 + extra;
    }

    /**
     * Returns the Version Number of the secondary header of a Space Packet.
     *
     * @param packet The packet.
     * @return The Version Number.
     * @throws MALException If the packet is too short to have one.
     */
    static int versionOf(final byte[] packet) throws MALException {
        if (packet.length < 7) {
            throw new MALException("The Space Packet of " + packet.length
                    + " octets has no secondary header");
        }
        return (packet[6] >> 5) & 0x7;
    }

    /**
     * Returns the Transaction Id of a Space Packet, which has a fixed offset in
     * either layout.
     *
     * @param packet The packet.
     * @return The Transaction Id.
     * @throws MALException If the packet is too short, or its layout unknown.
     */
    static long transactionIdOf(final byte[] packet) throws MALException {
        final int offset;
        switch (versionOf(packet)) {
            case VERSION_524_1_B_1:
                offset = 18;
                break;
            case VERSION_524_1_W_2:
                offset = 14;
                break;
            default:
                throw new MALException("Unsupported secondary header Version Number: "
                        + versionOf(packet));
        }
        if (packet.length < offset + 8) {
            throw new MALException("Truncated secondary header");
        }
        return ByteBuffer.wrap(packet).getLong(offset);
    }

    /**
     * Returns the length of the headers of a Space Packet carrying a MAL
     * message: the CCSDS primary header and the MAL secondary header, whose
     * optional fields make its length vary.
     *
     * @param factory The header stream factory.
     * @param configuration The SPP configuration of the packet's APID.
     * @param primaryApidQualifier The APID qualifier of the packet.
     * @param uriRep The URI representation.
     * @param packet The Space Packet.
     * @return The offset of the packet's body part.
     * @throws MALException If the header cannot be decoded.
     */
    static int encodedLength(final MALElementStreamFactory factory,
            final SPPConfiguration configuration, final int primaryApidQualifier,
            final SPPURIRepresentation uriRep, final byte[] packet) throws MALException {
        final ByteArrayInputStream bais = new ByteArrayInputStream(packet);
        final MALElementInputStream in = factory.createInputStream(bais);
        final Decoder[] used = new Decoder[1];
        in.readHeader(new SPPMessageHeader(factory, configuration, null,
                primaryApidQualifier, uriRep, null) {
            @Override
            public SPPMessageHeader decode(final MALDecoder decoder) throws MALException {
                final SPPMessageHeader header = super.decode(decoder);
                if (decoder instanceof Decoder) {
                    used[0] = (Decoder) decoder;
                }
                return header;
            }
        });
        if (used[0] == null) {
            throw new MALException("The SPP header decoder does not report the octets it consumed");
        }
        // Octets not consumed: those buffered by the decoder, and those it has
        // not read from the stream yet.
        return packet.length - used[0].getRemainingEncodedData().length - bais.available();
    }

    /**
     * Returns the source sequence counter of this header.
     *
     * @return The counter, or null if the header was created without one.
     */
    SPPSourceSequenceCounter getSourceSequenceCounter() {
        return ssCounter;
    }

    /**
     * Sets whether encoding takes a count from the source sequence counter.
     * Off for an encoding made only to measure the header, so that no count
     * is used up by it (a gap in the counts reads as a lost packet).
     *
     * @param take True to take a count on encoding (the default).
     */
    void setTakeSourceSequenceCount(final boolean take) {
        this.takeSourceSequenceCount = take;
    }

    @Override
    public SPPMessageHeader decode(final MALDecoder decoder) throws MALException {
        // CCSDS packet header
        final int ccsdsHdrPt1 = decoder.decodeUShort().getValue();
        final int ccsdsHdrPt2 = decoder.decodeUShort().getValue();
        decoder.decodeUShort();
        ssc = (short) (ccsdsHdrPt2 & 0x3FFF);
        segmentFlags = (ccsdsHdrPt2 & 0xC000);

        // MAL SPP Header
        short sduType = decoder.decodeUOctet().getValue();
        final int headerVersion = (sduType >> 5) & 0x7;
        if (headerVersion == VERSION_524_1_W_2) {
            return decodeDraft(decoder, ccsdsHdrPt1, (short) (sduType & 0x1F));
        }
        if (headerVersion != VERSION_524_1_B_1) {
            throw new MALException("Unsupported secondary header Version Number: " + headerVersion);
        }
        version = VERSION_524_1_B_1;
        serviceArea = decoder.decodeUShort();
        service = decoder.decodeUShort();
        operation = decoder.decodeUShort();
        areaVersion = decoder.decodeUOctet();
        final int moHdrPt1 = decoder.decodeUShort().getValue();
        int apidQualifier = decoder.decodeUShort().getValue();
        transactionId = decoder.decodeLong();
        if (transactionId == 0) {
            transactionId = (long) ssc;
        }
        short flags = decoder.decodeUOctet().getValue();
        Short sourceSubId = null;
        Short destSubId = null;

        if (0 != (flags & 0x80)) {
            sourceSubId = decoder.decodeUOctet().getValue();
        }

        if (0 != (flags & 0x40)) {
            destSubId = decoder.decodeUOctet().getValue();
        }

        if (0xC000 != segmentFlags) {
            segmentCounter = decoder.decodeUInteger().getValue();
        }

        // nasty hack for now
        MALDecoder usurperDecoder = decoder;
        if (!configuration.isFixedBody()) {
            FixedBinaryDecoder fixedDecoder = (FixedBinaryDecoder) decoder;
            usurperDecoder = new VariableBinaryDecoder(fixedDecoder.getBufferHolder(),
                    fixedDecoder.getTimeHandler());
        }

        /*
        if (0 != (flags & 0x20)) {
            priority = usurperDecoder.decodeUInteger();
        } else {
            priority = new UInteger(0);
        }
         */
        if (0 != (flags & 0x10)) {
            timestamp = usurperDecoder.decodeTime();
        } else {
            timestamp = new Time(new Date().getTime());
        }
        /*
        if (0 != (flags & 0x08)) {
            networkZone = usurperDecoder.decodeIdentifier();
        } else {
            networkZone = new Identifier("");
        }
        if (0 != (flags & 0x04)) {
            sessionName = usurperDecoder.decodeIdentifier();
        } else {
            sessionName = new Identifier("LIVE");
        }
        if (0 != (flags & 0x02)) {
            domain = (IdentifierList) usurperDecoder.decodeElement(new IdentifierList());
        } else {
            domain = new IdentifierList();
        }
         */
        if (0 != (flags & 0x01)) {
            authenticationId = usurperDecoder.decodeBlob();
        } else {
            authenticationId = new Blob(new byte[0]);
        }

        boolean isTC = 0 != (0x00001000 & ccsdsHdrPt1);
        int sourceQualifier;
        short sourceApid;
        int destQualifier;
        short destApid;

        if (isTC) {
            //TC
            sourceQualifier = apidQualifier;
            sourceApid = (short) (moHdrPt1 & 0x7FF);
            destQualifier = primaryApidQualifier;
            destApid = (short) (ccsdsHdrPt1 & 0x7FF);
        } else {
            // TM
            sourceQualifier = primaryApidQualifier;
            sourceApid = (short) (ccsdsHdrPt1 & 0x7FF);
            destQualifier = apidQualifier;
            destApid = (short) (moHdrPt1 & 0x7FF);
        }

        from = uriRepresentation.getURI(sourceQualifier, sourceApid, sourceSubId);
        to = uriRepresentation.getURI(destQualifier, destApid, destSubId);

        // QoSlevel = QoSLevel.fromOrdinal((moHdrPt1 & 0x6000) >> 13);
        // session = SessionType.fromOrdinal((moHdrPt1 & 0x1800) >> 11);
        interactionType = getInteractionType(sduType);
        interactionStage = getInteractionStage(sduType);
        isErrorMessage = 0 != (moHdrPt1 & 0x8000);

        return this;
    }

    /**
     * Decodes the secondary header in the layout of CCSDS 524.1-W-2, after its
     * first octet.
     *
     * @param decoder The decoder.
     * @param ccsdsHdrPt1 The first two octets of the primary header.
     * @param sduType The SDU Type.
     * @return This header.
     * @throws MALException If the header cannot be decoded.
     */
    private SPPMessageHeader decodeDraft(final MALDecoder decoder, final int ccsdsHdrPt1,
            final short sduType) throws MALException {
        version = VERSION_524_1_W_2;
        final SPPDraftEncoding.Reader in = new SPPDraftEncoding.Reader(decoder);
        serviceArea = new UShort(in.u16());
        service = new UShort(in.u16());
        operation = new UShort(in.u16());
        areaVersion = new UOctet((short) in.u8());
        transactionId = in.u64();
        final int flags = in.u8();
        timestamp = decoder.decodeTime();
        if (UNSEGMENTED != segmentFlags) {
            segmentCounter = in.u32();
        }

        // The APID identifies the source of telemetry and the destination of
        // a telecommand.
        final boolean isTC = 0 != (0x00001000 & ccsdsHdrPt1);
        final Identifier deduced = uriRepresentation.getURI(primaryApidQualifier,
                (short) (ccsdsHdrPt1 & 0x7FF), null);
        from = (0 != (flags & DRAFT_FROM_FLAG)) ? in.identifier() : (isTC ? null : deduced);
        to = (0 != (flags & DRAFT_TO_FLAG)) ? in.identifier() : (isTC ? deduced : null);
        supplements = (0 != (flags & DRAFT_SUPPLEMENTS_FLAG))
                ? in.supplements() : new NamedValueList();
        authenticationId = (0 != (flags & DRAFT_AUTHENTICATION_ID_FLAG))
                ? in.blob() : new Blob(new byte[0]);

        interactionType = getInteractionType(sduType);
        interactionStage = getInteractionStage(sduType);
        isErrorMessage = 0 != (flags & DRAFT_IS_ERROR_FLAG);
        return this;
    }

    public SPPConfiguration getConfiguration() {
        return configuration;
    }

    protected static int getErrorFlag(boolean isError) {
        if (isError) {
            return 0x00008000;
        }

        return 0;
    }

    protected int getQoSLevelBits() {
        // return QoSlevel.getOrdinal() << 13;
        return 1 << 13;
    }

    protected int getSessionBits() {
        // return session.getOrdinal() << 11;
        return 1 << 11;
    }

    public int getApidQualifier() {
        if (getPacketType() == 0) {
            //TM
            return uriRepresentation.getQualifier(from);
        } else {
            // TC
            return uriRepresentation.getQualifier(to);
        }
    }

    public short getApid() {
        if (getPacketType() == 0) {
            //TM
            return uriRepresentation.getApid(from);
        } else {
            // TC
            return uriRepresentation.getApid(to);
        }
    }

    public short getSSC() {
        if (ssc == -1) {
            return transactionId.shortValue();
        }

        return ssc;
    }

    public short getPacketType() {
        if (null != forceTC) {
            return forceTC ? 0x00001000 : (short) 0;
        } else {
            switch (interactionType.getValue()) {
                case InteractionType.SEND_VALUE:
                    return 0x00001000;
                case InteractionType.SUBMIT_VALUE:
                    if (MALSubmitOperation._SUBMIT_STAGE == interactionStage.getValue()) {
                        return 0x00001000;
                    }
                    return 0;
                case InteractionType.REQUEST_VALUE:
                    if (MALRequestOperation._REQUEST_STAGE == interactionStage.getValue()) {
                        return 0x00001000;
                    }
                    return 0;
                case InteractionType.INVOKE_VALUE:
                    if (MALInvokeOperation._INVOKE_STAGE == interactionStage.getValue()) {
                        return 0x00001000;
                    }
                    return 0;
                case InteractionType.PROGRESS_VALUE: {
                    if (MALProgressOperation._PROGRESS_STAGE == interactionStage.getValue()) {
                        return 0x00001000;
                    }
                    return 0;
                }
                case InteractionType.PUBSUB_VALUE: {
                    switch (interactionStage.getValue()) {
                        case MALPubSubOperation._REGISTER_STAGE:
                        case MALPubSubOperation._DEREGISTER_STAGE:
                        case MALPubSubOperation._PUBLISH_REGISTER_STAGE:
                        case MALPubSubOperation._PUBLISH_DEREGISTER_STAGE:
                            return 0x00001000;
                    }
                    return 0;
                }
            }
        }

        return 0;
    }

    public byte getSegmentFlags() {
        return (byte) (segmentFlags >> 8);
    }

    public void setSegmentFlags(byte segmentFlags) {
        this.segmentFlags = ((int) segmentFlags) << 8;
    }

    public long getSegmentCounter() {
        return segmentCounter;
    }

    protected static short getSDUType(InteractionType interactionType, UOctet interactionStage) {
        final short stage = (InteractionType.SEND_VALUE == interactionType.getValue()) ? 0
                : interactionStage.getValue();

        switch (interactionType.getValue()) {
            case InteractionType.SEND_VALUE:
                return 0;
            case InteractionType.SUBMIT_VALUE:
                if (MALSubmitOperation._SUBMIT_STAGE == stage) {
                    return 1;
                }
                return 2;
            case InteractionType.REQUEST_VALUE:
                if (MALRequestOperation._REQUEST_STAGE == stage) {
                    return 3;
                }
                return 4;
            case InteractionType.INVOKE_VALUE:
                if (MALInvokeOperation._INVOKE_STAGE == stage) {
                    return 5;
                } else if (MALInvokeOperation._INVOKE_ACK_STAGE == stage) {
                    return 6;
                }
                return 7;
            case InteractionType.PROGRESS_VALUE: {
                if (MALProgressOperation._PROGRESS_STAGE == stage) {
                    return 8;
                }
                if (MALProgressOperation._PROGRESS_ACK_STAGE == stage) {
                    return 9;
                } else if (MALProgressOperation._PROGRESS_UPDATE_STAGE == stage) {
                    return 10;
                }
                return 11;
            }
            case InteractionType.PUBSUB_VALUE: {
                switch (stage) {
                    case MALPubSubOperation._REGISTER_STAGE:
                        return 12;
                    case MALPubSubOperation._REGISTER_ACK_STAGE:
                        return 13;
                    case MALPubSubOperation._PUBLISH_REGISTER_STAGE:
                        return 14;
                    case MALPubSubOperation._PUBLISH_REGISTER_ACK_STAGE:
                        return 15;
                    case MALPubSubOperation._PUBLISH_STAGE:
                        return 16;
                    case MALPubSubOperation._NOTIFY_STAGE:
                        return 17;
                    case MALPubSubOperation._DEREGISTER_STAGE:
                        return 18;
                    case MALPubSubOperation._DEREGISTER_ACK_STAGE:
                        return 19;
                    case MALPubSubOperation._PUBLISH_DEREGISTER_STAGE:
                        return 20;
                    case MALPubSubOperation._PUBLISH_DEREGISTER_ACK_STAGE:
                        return 21;
                }
            }
        }

        return 0;
    }

    protected static InteractionType getInteractionType(short sduType) {
        switch (sduType) {
            case 0:
                return InteractionType.SEND;
            case 1:
            case 2:
                return InteractionType.SUBMIT;
            case 3:
            case 4:
                return InteractionType.REQUEST;
            case 5:
            case 6:
            case 7:
                return InteractionType.INVOKE;
            case 8:
            case 9:
            case 10:
            case 11:
                return InteractionType.PROGRESS;
        }

        return InteractionType.PUBSUB;
    }

    protected static UOctet getInteractionStage(short sduType) {
        switch (sduType) {
            case 0:
                return new UOctet((short) 0);
            case 1:
                return MALSubmitOperation.SUBMIT_STAGE;
            case 2:
                return MALSubmitOperation.SUBMIT_ACK_STAGE;
            case 3:
                return MALRequestOperation.REQUEST_STAGE;
            case 4:
                return MALRequestOperation.REQUEST_RESPONSE_STAGE;
            case 5:
                return MALInvokeOperation.INVOKE_STAGE;
            case 6:
                return MALInvokeOperation.INVOKE_ACK_STAGE;
            case 7:
                return MALInvokeOperation.INVOKE_RESPONSE_STAGE;
            case 8:
                return MALProgressOperation.PROGRESS_STAGE;
            case 9:
                return MALProgressOperation.PROGRESS_ACK_STAGE;
            case 10:
                return MALProgressOperation.PROGRESS_UPDATE_STAGE;
            case 11:
                return MALProgressOperation.PROGRESS_RESPONSE_STAGE;
            case 12:
                return MALPubSubOperation.REGISTER_STAGE;
            case 13:
                return MALPubSubOperation.REGISTER_ACK_STAGE;
            case 14:
                return MALPubSubOperation.PUBLISH_REGISTER_STAGE;
            case 15:
                return MALPubSubOperation.PUBLISH_REGISTER_ACK_STAGE;
            case 16:
                return MALPubSubOperation.PUBLISH_STAGE;
            case 17:
                return MALPubSubOperation.NOTIFY_STAGE;
            case 18:
                return MALPubSubOperation.DEREGISTER_STAGE;
            case 19:
                return MALPubSubOperation.DEREGISTER_ACK_STAGE;
            case 20:
                return MALPubSubOperation.PUBLISH_DEREGISTER_STAGE;
            case 21:
                return MALPubSubOperation.PUBLISH_DEREGISTER_ACK_STAGE;
        }

        LOGGER.log(Level.WARNING,
                "SPPMessageHeader: Unknown sdu value recieved during decoding of {0}",
                sduType);
        return null;
    }
}

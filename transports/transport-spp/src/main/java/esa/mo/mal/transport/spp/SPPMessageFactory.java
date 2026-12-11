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

import esa.mo.mal.impl.transport.MessageFactory;
import esa.mo.mal.impl.transport.TransportMessage;
import static esa.mo.mal.transport.spp.SPPBinding.APID_QUALIFIER_PROPERTY;
import static esa.mo.mal.transport.spp.SPPBinding.IS_TC_PACKET_PROPERTY;
import java.util.HashMap;
import java.util.Map;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALInteractionException;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;

/**
 * Creates the messages of one SPP endpoint: an SPP header, configured by the
 * endpoint's properties (APID qualifier, packet type, segmentation) and each
 * message's QoS properties, and a segment counter per interaction.
 */
final class SPPMessageFactory implements MessageFactory {

    private final MALElementStreamFactory hdrStreamFactory;
    private final SPPConfiguration configuration;
    private final int apidQualifier;
    private final Boolean forceTC;
    private final SPPURIRepresentation uriRep;
    private final SPPSourceSequenceCounter ssCounter;
    private final int secondaryHeaderVersion;
    private final Map<SegmentIndex, SPPSegmentCounter> segmentCounterMap = new HashMap<>();

    /**
     * @param hdrStreamFactory The header stream factory of the transport.
     * @param configuration The transport's SPP configuration.
     * @param apidQualifier The transport's APID qualifier.
     * @param uriRep The URI representation.
     * @param ssCounter The source sequence counter.
     * @param secondaryHeaderVersion The secondary header layout of the
     * messages, by its Version Number.
     * @param properties The endpoint's properties.
     */
    SPPMessageFactory(final MALElementStreamFactory hdrStreamFactory,
            final SPPConfiguration configuration, final int apidQualifier,
            final SPPURIRepresentation uriRep, final SPPSourceSequenceCounter ssCounter,
            final int secondaryHeaderVersion, final Map properties) {
        this.hdrStreamFactory = hdrStreamFactory;
        this.configuration = new SPPConfiguration(configuration, properties);
        int aq = apidQualifier;
        Boolean tc = null;
        if (properties != null) {
            if (properties.containsKey(APID_QUALIFIER_PROPERTY)) {
                aq = Integer.parseInt(properties.get(APID_QUALIFIER_PROPERTY).toString());
            }
            if (properties.containsKey(IS_TC_PACKET_PROPERTY)) {
                tc = Boolean.parseBoolean(properties.get(IS_TC_PACKET_PROPERTY).toString());
            }
        }
        this.apidQualifier = aq;
        this.forceTC = tc;
        this.uriRep = uriRep;
        this.ssCounter = ssCounter;
        this.secondaryHeaderVersion = secondaryHeaderVersion;
    }

    @Override
    public MALMessageHeader header(final MALMessageHeader h, final Map qosProperties) {
        final SPPMessageHeader header = new SPPMessageHeader(hdrStreamFactory,
                new SPPConfiguration(configuration, qosProperties),
                forceTC, apidQualifier, uriRep, ssCounter,
                h.getFrom(), h.getAuthenticationId(), h.getTo(), h.getTimestamp(),
                h.getInteractionType(), h.getInteractionStage(), h.getTransactionId(),
                h.getServiceArea(), h.getService(), h.getOperation(), h.getAreaVersion(),
                h.getIsErrorMessage(), h.getSupplements());
        header.setVersion(secondaryHeaderVersion);
        return header;
    }

    @Override
    public TransportMessage message(final MALMessageHeader header,
            final MALElementStreamFactory encFactory, final Map qosProperties,
            final Object... body) throws MALException {
        try {
            return new SPPMessage(hdrStreamFactory,
                    ((SPPMessageHeader) header).getConfiguration(),
                    getMessageSegmentCounter(header),
                    header, qosProperties, encFactory, body);
        } catch (MALInteractionException ex) {
            throw new MALException("Error creating message", ex);
        }
    }

    private synchronized SPPSegmentCounter getMessageSegmentCounter(MALMessageHeader hdr) {
        SegmentIndex idx = new SegmentIndex(hdr);

        SPPSegmentCounter cnt = segmentCounterMap.get(idx);

        if (cnt == null) {
            cnt = new SPPSegmentCounter();
            segmentCounterMap.put(idx, cnt);
        }

        return cnt;
    }

    private static class SegmentIndex {

        private final Identifier uriFrom;
        private final Identifier uriTo;
        private final InteractionType interactionType;
        private final Long transactionId;
        private final UShort serviceArea;
        private final UShort service;
        private final UShort operation;

        public SegmentIndex(MALMessageHeader hdr) {
            this.uriFrom = hdr.getFrom();
            this.uriTo = hdr.getTo();
            this.interactionType = hdr.getInteractionType();
            this.transactionId = hdr.getTransactionId();
            this.serviceArea = hdr.getServiceArea();
            this.service = hdr.getService();
            this.operation = hdr.getOperation();
        }

        @Override
        public int hashCode() {
            int hash = 3;
            hash = 47 * hash + (this.uriFrom != null ? this.uriFrom.hashCode() : 0);
            hash = 47 * hash + (this.uriTo != null ? this.uriTo.hashCode() : 0);
            hash = 47 * hash + (this.interactionType != null ? this.interactionType.hashCode() : 0);
            hash = 47 * hash + (this.transactionId != null ? this.transactionId.hashCode() : 0);
            hash = 47 * hash + (this.serviceArea != null ? this.serviceArea.hashCode() : 0);
            hash = 47 * hash + (this.service != null ? this.service.hashCode() : 0);
            hash = 47 * hash + (this.operation != null ? this.operation.hashCode() : 0);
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
            final SegmentIndex other = (SegmentIndex) obj;
            if (this.uriFrom != other.uriFrom
                    && (this.uriFrom == null || !this.uriFrom.equals(other.uriFrom))) {
                return false;
            }
            if (this.uriTo != other.uriTo
                    && (this.uriTo == null || !this.uriTo.equals(other.uriTo))) {
                return false;
            }
            /*
            if (this.domain != other.domain
                    && (this.domain == null || !this.domain.equals(other.domain))) {
                return false;
            }
            if (this.networkZone != other.networkZone
                    && (this.networkZone == null
                    || !this.networkZone.equals(other.networkZone))) {
                return false;
            }
            if (this.session != other.session
                    && (this.session == null
                    || !this.session.equals(other.session))) {
                return false;
            }
            if (this.sessionName != other.sessionName
                    && (this.sessionName == null
                    || !this.sessionName.equals(other.sessionName))) {
                return false;
            }
             */
            if (this.interactionType != other.interactionType
                    && (this.interactionType == null
                    || !this.interactionType.equals(other.interactionType))) {
                return false;
            }
            if (this.transactionId != other.transactionId
                    && (this.transactionId == null
                    || !this.transactionId.equals(other.transactionId))) {
                return false;
            }
            if (this.serviceArea != other.serviceArea
                    && (this.serviceArea == null
                    || !this.serviceArea.equals(other.serviceArea))) {
                return false;
            }
            if (this.service != other.service
                    && (this.service == null
                    || !this.service.equals(other.service))) {
                return false;
            }
            if (this.operation != other.operation
                    && (this.operation == null
                    || !this.operation.equals(other.operation))) {
                return false;
            }
            return true;
        }
    }
}

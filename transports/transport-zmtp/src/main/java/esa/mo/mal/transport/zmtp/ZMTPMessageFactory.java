/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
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

import esa.mo.mal.encoder.zmtp.header.ZMTPHeaderStreamFactory;
import esa.mo.mal.impl.transport.MessageFactory;
import esa.mo.mal.impl.transport.TransportMessage;
import java.util.Map;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALInteractionException;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;

/**
 * Creates the messages of one ZMTP endpoint: a ZMTP header, configured by the
 * endpoint's properties and each message's QoS properties, naming the body
 * encoding.
 */
final class ZMTPMessageFactory implements MessageFactory {

    private final ZMTPHeaderStreamFactory hdrStreamFactory;
    private final ZMTPConfiguration configuration;
    private final int bodyEncodingId;

    /**
     * @param hdrStreamFactory The header stream factory of the transport.
     * @param configuration The endpoint's ZMTP configuration.
     * @param bodyEncodingId The identifier of the transport's body encoding.
     */
    ZMTPMessageFactory(final ZMTPHeaderStreamFactory hdrStreamFactory,
            final ZMTPConfiguration configuration, final int bodyEncodingId) {
        this.hdrStreamFactory = hdrStreamFactory;
        this.configuration = configuration;
        this.bodyEncodingId = bodyEncodingId;
    }

    @Override
    public MALMessageHeader header(final MALMessageHeader h, final Map qosProperties) {
        final ZMTPMessageHeader header = new ZMTPMessageHeader(
                new ZMTPConfiguration(configuration, qosProperties),
                h.getFrom(), h.getAuthenticationId(), h.getTo(), h.getTimestamp(),
                h.getInteractionType(), h.getInteractionStage(), h.getTransactionId(),
                h.getServiceArea(), h.getService(), h.getOperation(), h.getAreaVersion(),
                h.getIsErrorMessage(), h.getSupplements());
        header.setBodyEncodingId(bodyEncodingId);
        return header;
    }

    @Override
    public TransportMessage message(final MALMessageHeader header,
            final MALElementStreamFactory encFactory, final Map qosProperties,
            final Object... body) throws MALException {
        try {
            return new ZMTPMessage(hdrStreamFactory, header, qosProperties, encFactory, body);
        } catch (MALInteractionException ex) {
            throw new MALException("Error creating message", ex);
        }
    }
}

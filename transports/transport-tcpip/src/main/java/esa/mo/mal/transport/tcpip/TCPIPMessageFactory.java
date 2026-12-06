/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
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

import esa.mo.mal.impl.transport.BodyEncoding;
import esa.mo.mal.impl.transport.MessageFactory;
import esa.mo.mal.impl.transport.TransportContext;
import esa.mo.mal.impl.transport.TransportMessage;
import esa.mo.mal.impl.transport.body.LazyMessageBody;
import java.util.Map;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;

/**
 * Creates the messages of a TCP/IP endpoint: a MAL/TCP header, which carries
 * the routing parts of the source and destination (the part of a URI after the
 * service delimiter) and the identifier of the body encoding.
 */
final class TCPIPMessageFactory implements MessageFactory {

    private final TransportContext context;

    /**
     * @param context The transport the endpoint belongs to.
     */
    TCPIPMessageFactory(final TransportContext context) {
        this.context = context;
    }

    @Override
    public MALMessageHeader header(final MALMessageHeader h, final Map qosProperties) {
        final String serviceFrom = context.getRoutingPart(h.getFrom().getValue());
        final String serviceTo = context.getRoutingPart(h.getTo().getValue());
        final TCPIPMessageHeader header = new TCPIPMessageHeader(h.getFrom(), serviceFrom,
                h.getAuthenticationId(), h.getTo(), serviceTo, h.getTimestamp(),
                h.getInteractionType(), h.getInteractionStage(), h.getTransactionId(),
                h.getServiceArea(), h.getService(), h.getOperation(), h.getAreaVersion(),
                h.getIsErrorMessage(), h.getSupplements());
        // An encoding without an identifier keeps the former value, 0.
        final BodyEncoding encoding = context.getBodyEncoding();
        header.setEncodingId((short) (encoding == null ? 0 : encoding.getId()));
        return header;
    }

    @Override
    public TransportMessage message(final MALMessageHeader header,
            final MALElementStreamFactory encFactory, final Map qosProperties,
            final Object... body) throws MALException {
        return new TCPIPMessage((TCPIPMessageHeader) header,
                LazyMessageBody.createMessageBody(header, encFactory, body), encFactory,
                qosProperties);
    }
}

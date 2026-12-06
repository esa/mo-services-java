/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO MAL Java Implementation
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
package esa.mo.mal.impl.transport;

import esa.mo.mal.impl.transport.body.LazyMessageBody;
import java.util.Map;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;

/**
 * Creates the messages an endpoint sends, for a binding whose header or
 * message carries more than the MAL header (for example the fields of the
 * MAL/TCP or MAL/SPP header). An endpoint builds the MAL header of each
 * message, with the endpoint's supplements merged in, and hands it here. The
 * {@link #STANDARD} factory keeps the MAL header and message as they are.
 */
public interface MessageFactory {

    /**
     * The factory of a binding that sends the MAL header and message as they
     * are.
     */
    MessageFactory STANDARD = new MessageFactory() {
    };

    /**
     * @param header The MAL header of a message being created.
     * @param qosProperties The QoS properties of the message; may be null.
     * @return The header the binding sends; by default the one given.
     */
    default MALMessageHeader header(final MALMessageHeader header, final Map qosProperties) {
        return header;
    }

    /**
     * @param header The header returned by {@link #header}.
     * @param encFactory The transport's stream factory.
     * @param qosProperties The QoS properties of the message; may be null.
     * @param body The body elements.
     * @return The message.
     * @throws MALException If the message cannot be created.
     */
    default TransportMessage message(final MALMessageHeader header,
            final MALElementStreamFactory encFactory, final Map qosProperties,
            final Object... body) throws MALException {
        return new TransportMessage(header,
                LazyMessageBody.createMessageBody(header, encFactory, body), encFactory,
                qosProperties);
    }
}

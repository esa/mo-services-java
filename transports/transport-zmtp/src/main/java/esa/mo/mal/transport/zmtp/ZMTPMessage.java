/* ----------------------------------------------------------------------------
 * Copyright (C) 2017      European Space Agency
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
import esa.mo.mal.impl.transport.TransportMessage;
import esa.mo.mal.impl.transport.body.LazyMessageBody;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Map;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALInteractionException;
import org.ccsds.moims.mo.mal.encoding.MALElementOutputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;

/**
 * ZMTP message class.
 */
public class ZMTPMessage extends TransportMessage {

    private final ZMTPHeaderStreamFactory hdrStreamFactory;

    /**
     * Constructor.
     *
     * @param hdrStreamFactory The stream factory to use for message header
     * encoding.
     * @param header The message header to use.
     * @param body the body of the message.
     * @param qosProperties The QoS properties for this message.
     * @param encFactory The stream factory to use for message body encoding.
     */
    public ZMTPMessage(final ZMTPHeaderStreamFactory hdrStreamFactory,
            MALMessageHeader header, LazyMessageBody body,
            MALElementStreamFactory encFactory, Map qosProperties) {
        super(header, body, encFactory, qosProperties);
        this.hdrStreamFactory = hdrStreamFactory;
    }

    /**
     * Constructor.
     *
     * @param hdrStreamFactory The stream factory to use for message header
     * encoding.
     * @param header The message header to use.
     * @param qosProperties The QoS properties for this message.
     * @param encFactory The stream factory to use for message body encoding.
     * @param body the body of the message.
     * @throws org.ccsds.moims.mo.mal.MALInteractionException If the operation
     * is unknown.
     */
    public ZMTPMessage(final ZMTPHeaderStreamFactory hdrStreamFactory,
            MALMessageHeader header, Map qosProperties, MALElementStreamFactory encFactory,
            Object... body) throws MALInteractionException {
        super(header, LazyMessageBody.createMessageBody(header, encFactory, body), encFactory,
                qosProperties);
        this.hdrStreamFactory = hdrStreamFactory;
    }

    @Override
    public void encodeMessage(final MALElementStreamFactory streamFactory,
            final MALElementOutputStream enc,
            final OutputStream lowLevelOutputStream,
            final boolean writeHeader) throws MALException {
        try {
            final ByteArrayOutputStream hdrBaos = new ByteArrayOutputStream();
            ((ZMTPMessageHeader) header).encode(hdrStreamFactory.getHeaderEncoder(hdrBaos));
            lowLevelOutputStream.write(hdrBaos.toByteArray());

            final ByteArrayOutputStream bodyBaos = new ByteArrayOutputStream();
            final MALElementOutputStream bodyEnc = streamFactory.createOutputStream(bodyBaos);
            super.encodeMessage(streamFactory, bodyEnc, bodyBaos, false);
            byte[] bodyData = bodyBaos.toByteArray();
            lowLevelOutputStream.write(bodyData);
        } catch (IOException ex) {
            throw new MALException("Internal error encoding message", ex);
        }
    }
}

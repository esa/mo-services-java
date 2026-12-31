/* ----------------------------------------------------------------------------
 * Copyright (C) 2016      European Space Agency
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
package esa.mo.mal.impl.interactionpatterns;

import esa.mo.mal.impl.ResolvedErrorBody;
import java.util.Map;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALPubSubOperation;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.transport.MALErrorBody;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;

/**
 * Handles the state machine for a consumer for a PUBSUB operation.
 */
public final class PubSubIPConsumerHandler extends SubmitIPConsumerHandler {

    /**
     * Constructor.
     *
     * @param syncOperation true if this is a isSynchronous call.
     * @param responseHolder The response holder.
     */
    public PubSubIPConsumerHandler(final boolean syncOperation,
            final OperationResponseHolder responseHolder) {
        super(InteractionType.PUBSUB, 0, syncOperation, responseHolder);
    }

    /**
     * Constructor.
     *
     * @param responseHolder The response holder.
     */
    public PubSubIPConsumerHandler(final OperationResponseHolder responseHolder) {
        super(InteractionType.PUBSUB, 0, false, responseHolder);
    }

    @Override
    protected boolean checkStage(final int stage) {
        switch (stage) {
            case MALPubSubOperation._REGISTER_ACK_STAGE:
            case MALPubSubOperation._PUBLISH_REGISTER_ACK_STAGE:
            case MALPubSubOperation._DEREGISTER_ACK_STAGE:
            case MALPubSubOperation._PUBLISH_DEREGISTER_ACK_STAGE:
                return true;
            default:
                return true;
        }
    }

    @Override
    protected void informListener(final MALMessage msg) throws MALException {
        MALMessageHeader header = msg.getHeader();

        if (header.getIsErrorMessage()) {
            informListenerOfError(
                    header, new ResolvedErrorBody(msg.getHeader(), (MALErrorBody) msg.getBody()), msg.getQoSProperties());
        } else if ((header.getInteractionStage().getValue() == MALPubSubOperation._PUBLISH_REGISTER_ACK_STAGE)
                || (header.getInteractionStage().getValue() == MALPubSubOperation._REGISTER_ACK_STAGE)) {
            responseHolder.getListener().registerAckReceived(header, msg.getQoSProperties());
        } else {
            responseHolder.getListener().deregisterAckReceived(header, msg.getQoSProperties());
        }
    }

    @Override
    protected void informListenerOfError(final MALMessageHeader hdr,
            final MALErrorBody error, final Map qosMap) throws MALException {
        responseHolder.getListener().registerErrorReceived(hdr, error, qosMap);
    }
}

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

import org.ccsds.moims.mo.mal.MALInvokeOperation;
import org.ccsds.moims.mo.mal.MALProgressOperation;
import org.ccsds.moims.mo.mal.MALPubSubOperation;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MALSubmitOperation;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;

/**
 * Tells the messages that start an interaction from the replies to it, by
 * their interaction stage.
 */
final class InteractionStages {

    private InteractionStages() {
    }

    /**
     * Whether a message replies to an interaction that its receiver initiated,
     * as a consumer, a subscriber or a publisher. A provider or a broker sends
     * these messages; the receiver's MAL hands them to the consumer side that
     * waits for them, never to a provider handler.
     *
     * @param header The header of the message.
     * @return true for a reply; false for a message that initiates an
     * interaction, which a provider or a broker handles.
     */
    static boolean isReply(final MALMessageHeader header) {
        final UOctet oStage = header.getInteractionStage();
        if (oStage == null) {
            return false; // A SEND has no stage and no reply
        }

        final short stage = oStage.getValue();
        switch (header.getInteractionType().getValue()) {
            case InteractionType.SUBMIT_VALUE:
                return stage == MALSubmitOperation._SUBMIT_ACK_STAGE;
            case InteractionType.REQUEST_VALUE:
                return stage == MALRequestOperation._REQUEST_RESPONSE_STAGE;
            case InteractionType.INVOKE_VALUE:
                return stage == MALInvokeOperation._INVOKE_ACK_STAGE
                        || stage == MALInvokeOperation._INVOKE_RESPONSE_STAGE;
            case InteractionType.PROGRESS_VALUE:
                return stage == MALProgressOperation._PROGRESS_ACK_STAGE
                        || stage == MALProgressOperation._PROGRESS_UPDATE_STAGE
                        || stage == MALProgressOperation._PROGRESS_RESPONSE_STAGE;
            case InteractionType.PUBSUB_VALUE:
                switch (stage) {
                    case MALPubSubOperation._REGISTER_ACK_STAGE:
                    case MALPubSubOperation._PUBLISH_REGISTER_ACK_STAGE:
                    case MALPubSubOperation._DEREGISTER_ACK_STAGE:
                    case MALPubSubOperation._PUBLISH_DEREGISTER_ACK_STAGE:
                    case MALPubSubOperation._NOTIFY_STAGE:
                        return true;
                    case MALPubSubOperation._PUBLISH_STAGE:
                        // A broker returns its error to the publisher in this stage
                        return Boolean.TRUE.equals(header.getIsErrorMessage());
                    default:
                        return false;
                }
            default:
                return false;
        }
    }

    /**
     * Whether a message goes from a publisher to its broker: a registration,
     * an update or a deregistration.
     *
     * @param header The header of the message.
     * @return true for a message of a publisher to its broker.
     */
    static boolean isFromPublisher(final MALMessageHeader header) {
        final UOctet oStage = header.getInteractionStage();
        if (oStage == null || header.getInteractionType().getValue() != InteractionType.PUBSUB_VALUE) {
            return false;
        }

        switch (oStage.getValue()) {
            case MALPubSubOperation._PUBLISH_REGISTER_STAGE:
            case MALPubSubOperation._PUBLISH_DEREGISTER_STAGE:
                return true;
            case MALPubSubOperation._PUBLISH_STAGE:
                // An error in this stage comes from the broker
                return !Boolean.TRUE.equals(header.getIsErrorMessage());
            default:
                return false;
        }
    }
}

/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Transport Testbed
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
package esa.mo.testbed.transport.perf;

/**
 * The message exchange of a flow, modelled on the MAL interaction patterns:
 * the number and order of messages each pattern puts on a transport. The MAL
 * layer itself (encoding, dispatch) is not involved; the harness measures the
 * transport and the chain.
 */
public enum Pattern {

    /**
     * One message, no reply.
     */
    SEND,
    /**
     * A message and one acknowledgement.
     */
    SUBMIT,
    /**
     * A message and one response.
     */
    REQUEST,
    /**
     * A message, an acknowledgement, then a response.
     */
    INVOKE,
    /**
     * A message, an acknowledgement, a number of updates, then a response.
     */
    PROGRESS,
    /**
     * One message to each subscriber node, no reply.
     */
    PUBLISH;

    /**
     * @param progressUpdates The updates of a {@link #PROGRESS} exchange.
     * @return The replies to one message.
     */
    public int replies(final int progressUpdates) {
        switch (this) {
            case SUBMIT:
            case REQUEST:
                return 1;
            case INVOKE:
                return 2;
            case PROGRESS:
                return 2 + progressUpdates;
            default:
                return 0;
        }
    }
}

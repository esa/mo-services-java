/* ----------------------------------------------------------------------------
 * Copyright (C) 2027      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Generic Transport Framework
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
package esa.mo.mal.impl.transport.body;

import org.ccsds.moims.mo.mal.MALException;

/**
 * Thrown if the body of a received message cannot be read. The log says so
 * already when it is thrown, so that whoever catches it does not log it again.
 */
public final class UnreadableBodyException extends MALException {

    private static final long serialVersionUID = 1L;

    /**
     * Constructor.
     *
     * @param cause Why the body cannot be read.
     */
    UnreadableBodyException(final Exception cause) {
        super((cause instanceof MALException) ? cause.getMessage() : cause.toString(), cause);
    }
}

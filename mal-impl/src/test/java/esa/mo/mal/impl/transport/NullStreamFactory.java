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

import java.io.InputStream;
import java.io.OutputStream;
import java.util.Map;
import org.ccsds.moims.mo.mal.encoding.MALElementInputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementOutputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;

/**
 * A stream factory for transports under test whose messages are never encoded
 * by element streams.
 */
public final class NullStreamFactory extends MALElementStreamFactory {

    @Override
    protected void init(final Map properties) {
        // nothing to configure
    }

    @Override
    public MALElementInputStream createInputStream(final InputStream is) {
        throw new UnsupportedOperationException("not used by the tests");
    }

    @Override
    public MALElementOutputStream createOutputStream(final OutputStream os) {
        throw new UnsupportedOperationException("not used by the tests");
    }
}

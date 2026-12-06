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

import esa.mo.mal.impl.transport.ChainTransport;
import java.util.Map;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.MALTransport;
import org.ccsds.moims.mo.mal.transport.MALTransportFactory;

/**
 * Instance of the transport factory for a TCP/IP transport.
 */
public class ZMTPTransportFactoryImpl extends MALTransportFactory {

    private ChainTransport transport = null;

    /**
     * Constructor.
     *
     * @param protocol The protocol string.
     */
    public ZMTPTransportFactoryImpl(final String protocol) {
        super(protocol);
    }

    @Override
    public synchronized MALTransport createTransport(final Map properties) throws MALException {
        if (transport == null) {
            transport = new ChainTransport(getProtocol(),
                    new ZMTPBinding(false, properties, new ZMTPURIMapping(properties)), properties);
            transport.init();
        }

        return transport;
    }
}

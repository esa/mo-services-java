/* ----------------------------------------------------------------------------
 * Copyright (C) 2024      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Transport - HTTP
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
package esa.mo.mal.transport.http.receiving;

import esa.mo.mal.impl.transport.TransportMessage;
import esa.mo.mal.impl.transport.body.LazyMessageBody;
import esa.mo.mal.transport.http.HTTPBinding;
import esa.mo.mal.transport.http.api.IContextHandler;
import esa.mo.mal.transport.http.api.IHttpRequest;
import esa.mo.mal.transport.http.api.IHttpResponse;
import esa.mo.mal.transport.http.util.HttpApiImplException;
import esa.mo.mal.transport.http.util.HttpCompression;
import java.io.ByteArrayInputStream;
import java.util.HashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.encoding.MALElementInputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;

/**
 * The HttpHandler implementation for the MAL HTTP Transport Server. Reads the
 * encoded MAL message from the HTTP request and forwards it to the
 * HTTPBinding.
 */
public class HTTPContextHandlerNoEncoding implements IContextHandler {

    protected final HTTPBinding transport;
    protected byte[] data;
    /**
     * True if the request accepts a reply in gzip.
     */
    protected boolean acceptsGzip;

    /**
     * Constructor.
     *
     * @param transport The parent HTTP transport.
     */
    public HTTPContextHandlerNoEncoding(HTTPBinding transport) {
        this.transport = transport;
    }

    @Override
    public IContextHandler forRequest() {
        // The body read in processRequest is held for finishHandling, so each
        // request needs its own handler.
        return new HTTPContextHandlerNoEncoding(transport);
    }

    @Override
    public void processRequest(IHttpRequest request) throws HttpApiImplException {
        readBody(request);
    }

    /**
     * Reads the body of a request, decompressed according to its
     * {@code Content-Encoding}, and whether it accepts a reply in gzip.
     *
     * @param request The request.
     * @throws HttpApiImplException If the body cannot be read or decoded.
     */
    protected void readBody(IHttpRequest request) throws HttpApiImplException {
        data = HttpCompression.decode(request.getRequestHeader(HttpCompression.CONTENT_ENCODING),
                request.readFullBody());
        acceptsGzip = HttpCompression.acceptsGzip(
                request.getRequestHeader(HttpCompression.ACCEPT_ENCODING));
    }

    @Override
    public void processResponse(IHttpResponse response) throws HttpApiImplException {
        response.setStatusCode(204);
        response.send();
    }

    @Override
    public void finishHandling() {
        try {
            MALElementStreamFactory encFactory = transport.getStreamFactory();
            final ByteArrayInputStream bais = new ByteArrayInputStream(data);
            final MALElementInputStream enc = encFactory.createInputStream(bais);

            MALMessageHeader header = enc.readHeader(new MALMessageHeader());
            LazyMessageBody lazyBody = LazyMessageBody.createMessageBody(header, encFactory, enc);
            TransportMessage malMsg = new TransportMessage(header, lazyBody, encFactory, new HashMap());

            transport.receiveMessage(malMsg);
        } catch (MALException ex) {
            Logger.getLogger(HTTPContextHandlerNoEncoding.class.getName()).log(Level.SEVERE, null, ex);
        }
    }
}

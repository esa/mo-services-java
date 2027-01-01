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
import esa.mo.mal.impl.transport.UnreadableMessageLog;
import esa.mo.mal.impl.transport.body.LazyMessageBody;
import esa.mo.mal.transport.http.HTTPBinding;
import esa.mo.mal.transport.http.api.IContextHandler;
import esa.mo.mal.transport.http.api.IHttpRequest;
import esa.mo.mal.transport.http.api.IHttpResponse;
import esa.mo.mal.transport.http.util.BodyTooLargeException;
import esa.mo.mal.transport.http.util.HttpApiImplException;
import esa.mo.mal.transport.http.util.HttpCompression;
import java.io.ByteArrayInputStream;
import java.util.HashMap;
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
     * Why the message was refused; null if it was not.
     */
    protected String refusal;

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
     * {@code Content-Encoding}, and whether it accepts a reply in gzip. A body
     * beyond the maximum message size is refused, and not kept.
     *
     * @param request The request.
     * @throws HttpApiImplException If the body cannot be read or decoded.
     */
    protected void readBody(IHttpRequest request) throws HttpApiImplException {
        final int maximum = transport.chainSettings().maxMessageBytes();
        final String contentEncoding = request.getRequestHeader(HttpCompression.CONTENT_ENCODING);
        try {
            HttpCompression.checkLength(contentEncoding,
                    request.getRequestHeader(HttpCompression.CONTENT_LENGTH), maximum);
            data = HttpCompression.decode(contentEncoding, request.readFullBody(), maximum);
        } catch (BodyTooLargeException ex) {
            refusal = ex.getMessage();
            request.discardBody();
        }
        acceptsGzip = HttpCompression.acceptsGzip(
                request.getRequestHeader(HttpCompression.ACCEPT_ENCODING));
    }

    @Override
    public void processResponse(IHttpResponse response) throws HttpApiImplException {
        response.setStatusCode((refusal == null) ? 204 : 413);
        response.send();
    }

    @Override
    public void finishHandling() {
        if (refusal != null) {
            HTTPBinding.RLOGGER.warning(refusal);
            return;
        }
        try {
            MALElementStreamFactory encFactory = transport.getStreamFactory();
            final ByteArrayInputStream bais = new ByteArrayInputStream(data);
            final MALElementInputStream enc = encFactory.createInputStream(bais);

            MALMessageHeader header = enc.readHeader(new MALMessageHeader());
            LazyMessageBody lazyBody = LazyMessageBody.createMessageBody(header, encFactory, enc);
            TransportMessage malMsg = new TransportMessage(header, lazyBody, encFactory, new HashMap());

            transport.receiveMessage(malMsg);
        } catch (MALException ex) {
            UnreadableMessageLog.log(null, "its header", ex);
        } catch (RuntimeException ex) {
            UnreadableMessageLog.log(null, "its header", ex);
        }
    }
}

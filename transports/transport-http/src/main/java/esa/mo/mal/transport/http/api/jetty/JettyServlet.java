/* ----------------------------------------------------------------------------
 * Copyright (C) 2014      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO HTTP Transport Framework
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
package esa.mo.mal.transport.http.api.jetty;

import esa.mo.mal.transport.http.api.IContextHandler;
import esa.mo.mal.transport.http.util.HttpApiImplException;
import java.io.IOException;
import javax.servlet.AsyncContext;
import javax.servlet.AsyncEvent;
import javax.servlet.AsyncListener;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * An implementation of the javax.servlet.http.HttpServlet interface to be
 * embedded into JettyServer.
 */
public class JettyServlet extends HttpServlet {

    /**
     * Does nothing, but Jetty answers an exception in an asynchronous request
     * only if the request has a listener. Without it, the client would wait for
     * an answer that never comes.
     */
    private static final AsyncListener ANSWER_EXCEPTIONS = new AsyncListener() {
        @Override
        public void onStartAsync(AsyncEvent event) {
        }

        @Override
        public void onError(AsyncEvent event) {
        }

        @Override
        public void onTimeout(AsyncEvent event) {
        }

        @Override
        public void onComplete(AsyncEvent event) {
        }
    };

    @Override
    public void doPost(HttpServletRequest request, HttpServletResponse response) throws ServletException, IOException {
        IContextHandler contextHandler = (IContextHandler) getServletContext().getAttribute("AbstractContextHandler");
        try {
            // The response stays open after this call returns, until the
            // handler sends it (a reply may come later), with no time limit.
            final AsyncContext async = request.startAsync(request, response);
            async.setTimeout(0);
            async.addListener(ANSWER_EXCEPTIONS);
            // One handler per request: they carry state between the three calls
            // below, and requests are served concurrently.
            IContextHandler handler = contextHandler.forRequest();
            handler.processRequest(new JettyHttpRequest(request));
            handler.processResponse(new JettyHttpResponse(response, async));
            handler.finishHandling();
        } catch (HttpApiImplException ex) {
            throw new IOException("JettyServlet: HttpApiImplException at doPost", ex);
        }
    }
}

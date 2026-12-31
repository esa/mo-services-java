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
import esa.mo.mal.transport.http.api.IHttpServer;
import esa.mo.mal.transport.http.util.HttpApiImplException;
import esa.mo.mal.transport.http.util.SSLHelper;
import java.io.IOException;
import java.net.InetSocketAddress;
import javax.net.ssl.SSLContext;
import org.eclipse.jetty.ee8.servlet.ServletContextHandler;
import org.eclipse.jetty.http.UriCompliance;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.util.ssl.SslContextFactory;

/**
 * An implementation of the AbstractHttpServer interface based on
 * org.eclipse.jetty.server.Server.
 */
public class JettyServer implements IHttpServer {

    protected Server server;
    private ServerConnector connector;

    @Override
    public void initServer(InetSocketAddress serverSocket, boolean useHttps,
            String keystoreFilename, String keystorePassword) throws HttpApiImplException {
        server = new Server();
        HttpConfiguration configuration = new HttpConfiguration();
        // Accepts any name of a provider, also one with %2F or //
        configuration.setUriCompliance(UriCompliance.LEGACY);
        HttpConnectionFactory connectionFactory = new HttpConnectionFactory(configuration);
        if (useHttps) {
            SSLContext sslContext = SSLHelper.createSSLContext(keystoreFilename, keystorePassword);
            SslContextFactory.Server sslFactory = new SslContextFactory.Server();
            sslFactory.setSslContext(sslContext);
            // The client checks the certificate. It can reach the server under a
            // name that is not in it, which Jetty would refuse by default.
            configuration.addCustomizer(new SecureRequestCustomizer(false));
            connector = new ServerConnector(server, sslFactory, connectionFactory);
        } else {
            connector = new ServerConnector(server, connectionFactory);
        }
        connector.setHost(serverSocket.getHostName());
        connector.setPort(serverSocket.getPort());
        server.addConnector(connector);
        try {
            // Binds the port already here, as the server of the JDK does
            connector.open();
        } catch (IOException ex) {
            throw new HttpApiImplException("JettyServer: IOException at initServer()", ex);
        }
    }

    @Override
    public void addContextHandler(IContextHandler contextHandler) {
        ServletContextHandler servletContext = new ServletContextHandler(server, "/");
        servletContext.setAttribute("AbstractContextHandler", contextHandler);
        // The servlet answers asynchronously: a reply may be sent later.
        servletContext.addServlet(JettyServlet.class, "/").setAsyncSupported(true);
    }

    @Override
    public void startServer() throws HttpApiImplException {
        try {
            server.start();
        } catch (Exception ex) {
            throw new HttpApiImplException("JettyServer: Exception at startServer()", ex);
        }
    }

    @Override
    public void stopServer() throws HttpApiImplException {
        try {
            server.stop();
            connector.close(); // A server that was not started does not do it
        } catch (Exception ex) {
            throw new HttpApiImplException("JettyServer: Exception at stopServer()", ex);
        }
    }
}

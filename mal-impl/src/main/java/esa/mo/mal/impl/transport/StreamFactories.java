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

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;

/**
 * The encodings of a transport: the stream factory of its own encoding, and
 * the factories for decoding bodies received in another encoding, created when
 * first needed.
 */
final class StreamFactories {

    private final Map properties;
    private final MALElementStreamFactory own;
    private final BodyEncoding ownEncoding;
    private final Map<BodyEncoding, MALElementStreamFactory> others = new ConcurrentHashMap<>();

    /**
     * @param protocol The transport's protocol, which selects its encoding.
     * @param properties The transport's properties; may be null.
     * @throws MALException If the encoding's factory cannot be created.
     */
    StreamFactories(final String protocol, final Map properties) throws MALException {
        this.properties = properties;
        this.own = MALElementStreamFactory.newFactory(protocol, properties);
        this.ownEncoding = BodyEncoding.of(own);
    }

    /**
     * @return The stream factory of the transport's own encoding.
     */
    MALElementStreamFactory own() {
        return own;
    }

    /**
     * @return The transport's own encoding, or null if its factory has no
     * identifier.
     */
    BodyEncoding ownEncoding() {
        return ownEncoding;
    }

    /**
     * @param encoding An encoding.
     * @return The own factory if it produces that encoding, otherwise a factory
     * of the encoding's own class.
     * @throws MALException If the factory cannot be created.
     */
    MALElementStreamFactory forEncoding(final BodyEncoding encoding) throws MALException {
        if (encoding == ownEncoding) {
            return own;
        }
        MALElementStreamFactory factory = others.get(encoding);
        if (factory == null) {
            factory = MALElementStreamFactory.newFactoryForClass(
                    encoding.getFactoryClassName(), properties);
            final MALElementStreamFactory existing = others.putIfAbsent(encoding, factory);
            if (existing != null) {
                factory = existing;
            }
        }
        return factory;
    }
}

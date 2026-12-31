/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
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
package esa.mo.mal.transport.http.util;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

/**
 * Reads the body of an HTTP message.
 */
public final class HttpBody {

    private HttpBody() {
    }

    /**
     * Reads a body of a declared length. The peer declares the length, so the
     * memory for the body is reserved as its data arrives.
     *
     * @param in The stream to read the body from.
     * @param length The length of the body, from the header of the message.
     * @return The complete body.
     * @throws IOException If the stream fails, or ends before the body does.
     */
    public static byte[] read(final InputStream in, final int length) throws IOException {
        final byte[] body = in.readNBytes(length);
        if (body.length < length) {
            throw new EOFException("The stream ended after " + body.length + " of the " + length
                    + " bytes of a body");
        }
        return body;
    }
}

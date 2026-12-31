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

import esa.mo.mal.transport.http.api.IHttpResponse;
import esa.mo.mal.transport.http.api.IPostClient;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.ccsds.moims.mo.mal.MALException;

/**
 * The gzip content coding of HTTP bodies (RFC 9110, section 8.4).
 *
 * <p>
 * With compression on, a transport compresses the body of each request it
 * sends ({@code Content-Encoding: gzip}) and announces that it accepts
 * compressed replies ({@code Accept-Encoding: gzip}); it compresses the body
 * of a reply when the request accepted gzip. Whatever the setting, a received
 * body in gzip is decompressed; any content coding other than gzip and
 * identity is rejected. A peer that does not support compression cannot read
 * a compressed request, so both ends must support it before it is turned on.
 */
public final class HttpCompression {

    /**
     * The compression of what the transport sends: {@code none} (the default)
     * or {@code gzip}.
     */
    public static final String PROPERTY_COMPRESSION
            = "org.ccsds.moims.mo.mal.transport.http.compression";
    /**
     * With compression on, the level, from 1 (fastest) to 9 (smallest).
     * Defaults to {@value #DEFAULT_COMPRESSION_LEVEL}.
     */
    public static final String PROPERTY_COMPRESSION_LEVEL
            = "org.ccsds.moims.mo.mal.transport.http.compressionlevel";
    /**
     * The default compression level, zlib's.
     */
    public static final int DEFAULT_COMPRESSION_LEVEL = 6;
    /**
     * The level of a transport that does not compress.
     */
    public static final int NO_COMPRESSION = -1;
    /**
     * The name of the content coding.
     */
    public static final String GZIP = "gzip";
    /**
     * The header naming the content coding of a body.
     */
    public static final String CONTENT_ENCODING = "Content-Encoding";
    /**
     * The header naming the content codings that a reply may use.
     */
    public static final String ACCEPT_ENCODING = "Accept-Encoding";
    /**
     * The header with the length of a body.
     */
    public static final String CONTENT_LENGTH = "Content-Length";

    private HttpCompression() {
    }

    /**
     * Reads the compression settings.
     *
     * @param properties The transport properties, or null.
     * @return The compression level, or {@link #NO_COMPRESSION}.
     * @throws MALException If a setting has an invalid value.
     */
    public static int compressionLevel(final Map properties) throws MALException {
        final Object mode = (properties != null) ? properties.get(PROPERTY_COMPRESSION) : null;
        final String text = (mode == null) ? "" : mode.toString().trim();
        if (text.isEmpty() || "none".equalsIgnoreCase(text)) {
            return NO_COMPRESSION;
        }
        if (!GZIP.equalsIgnoreCase(text)) {
            throw new MALException("Property " + PROPERTY_COMPRESSION
                    + " must be none or gzip: " + mode);
        }
        final Object level = properties.get(PROPERTY_COMPRESSION_LEVEL);
        if (level == null || level.toString().trim().isEmpty()) {
            return DEFAULT_COMPRESSION_LEVEL;
        }
        try {
            final int parsed = Integer.parseInt(level.toString().trim());
            if (parsed < 1 || parsed > 9) {
                throw new MALException("Property " + PROPERTY_COMPRESSION_LEVEL
                        + " must be between 1 and 9: " + level);
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new MALException("Property " + PROPERTY_COMPRESSION_LEVEL
                    + " is not a number: " + level, ex);
        }
    }

    /**
     * @param data The data.
     * @param level The level, from 1 to 9.
     * @return The data in gzip.
     * @throws HttpApiImplException If the data cannot be compressed.
     */
    public static byte[] gzip(final byte[] data, final int level) throws HttpApiImplException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(32, data.length / 2));
        try (OutputStream gzip = new LeveledGzipOutputStream(out, level)) {
            gzip.write(data);
        } catch (IOException ex) {
            throw new HttpApiImplException("Could not compress an HTTP body", ex);
        }
        return out.toByteArray();
    }

    /**
     * @param data Data in gzip.
     * @return The data decompressed.
     * @throws HttpApiImplException If the data is not valid gzip.
     */
    public static byte[] gunzip(final byte[] data) throws HttpApiImplException {
        return gunzip(data, Integer.MAX_VALUE);
    }

    /**
     * @param data Data in gzip.
     * @param maximum The bytes at which to stop.
     * @return The data decompressed.
     * @throws BodyTooLargeException If the data decompressed is longer.
     * @throws HttpApiImplException If the data is not valid gzip.
     */
    public static byte[] gunzip(final byte[] data, final int maximum)
            throws HttpApiImplException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(
                (int) Math.min(maximum, 4L * data.length));
        try (InputStream gzip = new GZIPInputStream(new ByteArrayInputStream(data))) {
            final byte[] buffer = new byte[8192];
            int read;
            while ((read = gzip.read(buffer)) > 0) {
                if (read > maximum - out.size()) {
                    throw new BodyTooLargeException("Refused a message of more than "
                            + maximum + " bytes after decompression");
                }
                out.write(buffer, 0, read);
            }
        } catch (IOException ex) {
            throw new HttpApiImplException("Could not decompress an HTTP body in gzip", ex);
        }
        return out.toByteArray();
    }

    /**
     * Returns the length of the longest body in gzip to receive: data that does
     * not compress is a little longer in gzip.
     *
     * @param maximum The bytes of the longest message to receive.
     * @return The bytes of the longest body that can carry it.
     */
    public static int longestBody(final int maximum) {
        return (int) Math.min(Integer.MAX_VALUE, maximum + maximum / 4L + 1024);
    }

    /**
     * Refuses a body by the length that its header declares, before it is read.
     *
     * @param contentEncoding The value of the {@value #CONTENT_ENCODING} header;
     * null or empty for none.
     * @param contentLength The value of the {@value #CONTENT_LENGTH} header;
     * null or empty for none.
     * @param maximum The bytes of the longest message to receive.
     * @throws BodyTooLargeException If the body is longer.
     */
    public static void checkLength(final String contentEncoding, final String contentLength,
            final int maximum) throws BodyTooLargeException {
        final long length;
        try {
            length = Long.parseLong((contentLength == null) ? "0" : contentLength.trim());
        } catch (NumberFormatException ex) {
            // No length: checked once the body was read
            return;
        }
        final boolean coded = contentEncoding != null && !contentEncoding.trim().isEmpty();
        if (length > (coded ? longestBody(maximum) : maximum)) {
            throw new BodyTooLargeException("Refused a message of " + length
                    + " bytes: the maximum is " + maximum);
        }
    }

    private static byte[] atMost(final byte[] data, final int maximum)
            throws BodyTooLargeException {
        checkLength(null, Integer.toString(data.length), maximum);
        return data;
    }

    /**
     * Decodes a received body according to its {@value #CONTENT_ENCODING}
     * header: the codings are undone in the reverse of the order listed.
     *
     * @param contentEncoding The header's value; null or empty for none.
     * @param data The body received.
     * @return The body decoded.
     * @throws HttpApiImplException If a coding is neither gzip nor identity,
     * or the body is not valid gzip.
     */
    public static byte[] decode(final String contentEncoding, final byte[] data)
            throws HttpApiImplException {
        return decode(contentEncoding, data, Integer.MAX_VALUE);
    }

    /**
     * As {@link #decode(String, byte[])}, with a maximum.
     *
     * @param contentEncoding The header's value; null or empty for none.
     * @param data The body received.
     * @param maximum The bytes of the longest message to receive.
     * @return The body decoded.
     * @throws BodyTooLargeException If the body decoded is longer.
     * @throws HttpApiImplException If a coding is neither gzip nor identity,
     * or the body is not valid gzip.
     */
    public static byte[] decode(final String contentEncoding, final byte[] data,
            final int maximum) throws HttpApiImplException {
        if (data == null) {
            return null;
        }
        if (contentEncoding == null || contentEncoding.trim().isEmpty()) {
            return atMost(data, maximum);
        }
        final String[] codings = contentEncoding.split(",");
        byte[] decoded = data;
        for (int i = codings.length - 1; i >= 0; i--) {
            final String coding = codings[i].trim().toLowerCase(Locale.ROOT);
            if (coding.isEmpty() || "identity".equals(coding)) {
                continue;
            }
            if (!GZIP.equals(coding) && !"x-gzip".equals(coding)) {
                throw new HttpApiImplException("Unsupported " + CONTENT_ENCODING + ": "
                        + contentEncoding, null);
            }
            decoded = gunzip(decoded, maximum);
        }
        return atMost(decoded, maximum);
    }

    /**
     * @param acceptEncoding The value of an {@value #ACCEPT_ENCODING} header;
     * null or empty for none.
     * @return True if it accepts gzip.
     */
    public static boolean acceptsGzip(final String acceptEncoding) {
        if (acceptEncoding == null) {
            return false;
        }
        for (final String entry : acceptEncoding.split(",")) {
            final String[] parts = entry.split(";");
            final String coding = parts[0].trim().toLowerCase(Locale.ROOT);
            if (!GZIP.equals(coding) && !"x-gzip".equals(coding) && !"*".equals(coding)) {
                continue;
            }
            boolean acceptable = true;
            for (int i = 1; i < parts.length; i++) {
                final String parameter = parts[i].trim().toLowerCase(Locale.ROOT);
                if (parameter.startsWith("q=")) {
                    try {
                        acceptable = Double.parseDouble(parameter.substring(2).trim()) > 0;
                    } catch (NumberFormatException ex) {
                        acceptable = false;
                    }
                }
            }
            if (acceptable) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the client through which a transport sends a request: one that
     * decodes a reply in gzip and, with a compression level, compresses the
     * request.
     *
     * @param client The client.
     * @param level The compression level, or {@link #NO_COMPRESSION}.
     * @param maximum The bytes of the longest reply to receive.
     * @return The client to use.
     */
    public static IPostClient client(final IPostClient client, final int level,
            final int maximum) {
        return new CodingPostClient(client, level, maximum);
    }

    /**
     * Returns the response through which a transport sends a reply: one that
     * compresses its body.
     *
     * @param response The response.
     * @param level The compression level.
     * @return The response to use.
     */
    public static IHttpResponse compressing(final IHttpResponse response, final int level) {
        return new CompressingResponse(response, level);
    }

    /**
     * A gzip stream at a given level.
     */
    private static final class LeveledGzipOutputStream extends GZIPOutputStream {

        LeveledGzipOutputStream(final OutputStream out, final int level) throws IOException {
            super(out);
            def.setLevel(level);
        }
    }

    /**
     * A client that codes the bodies of a request and its reply.
     */
    private static final class CodingPostClient implements IPostClient {

        private final IPostClient client;
        private final int level;
        private final int maximum;

        CodingPostClient(final IPostClient client, final int level, final int maximum) {
            this.client = client;
            this.level = level;
            this.maximum = maximum;
        }

        @Override
        public void initAndConnectClient(final String remoteUrl, final boolean useHttps,
                final String keystoreFilename, final String keystorePassword)
                throws HttpApiImplException {
            client.initAndConnectClient(remoteUrl, useHttps, keystoreFilename, keystorePassword);
        }

        @Override
        public void setRequestReferer(final String referer) {
            client.setRequestReferer(referer);
        }

        @Override
        public void setRequestHeader(final String headerName, final String headerValue) {
            client.setRequestHeader(headerName, headerValue);
        }

        @Override
        public void writeFullRequestBody(final byte[] data) throws HttpApiImplException {
            if (level == NO_COMPRESSION) {
                client.writeFullRequestBody(data);
                return;
            }
            client.setRequestHeader(ACCEPT_ENCODING, GZIP);
            if (data == null || data.length == 0) {
                client.writeFullRequestBody(data);
                return;
            }
            client.setRequestHeader(CONTENT_ENCODING, GZIP);
            client.writeFullRequestBody(gzip(data, level));
        }

        @Override
        public void sendRequest() throws HttpApiImplException {
            client.sendRequest();
        }

        @Override
        public int getStatusCode() throws HttpApiImplException {
            return client.getStatusCode();
        }

        @Override
        public String getResponseReferer() {
            return client.getResponseReferer();
        }

        @Override
        public String getResponseHeader(final String headerName) {
            return client.getResponseHeader(headerName);
        }

        @Override
        public byte[] readFullResponseBody() throws HttpApiImplException {
            final String contentEncoding = client.getResponseHeader(CONTENT_ENCODING);
            checkLength(contentEncoding, client.getResponseHeader(CONTENT_LENGTH), maximum);
            return decode(contentEncoding, client.readFullResponseBody(), maximum);
        }

        @Override
        public void shutDown() throws HttpApiImplException {
            client.shutDown();
        }
    }

    /**
     * A response that compresses its body.
     */
    private static final class CompressingResponse implements IHttpResponse {

        private final IHttpResponse response;
        private final int level;

        CompressingResponse(final IHttpResponse response, final int level) {
            this.response = response;
            this.level = level;
        }

        @Override
        public void setStatusCode(final int statusCode) {
            response.setStatusCode(statusCode);
        }

        @Override
        public void setReferer(final String referer) {
            response.setReferer(referer);
        }

        @Override
        public void setResponseHeader(final String headerName, final String headerValue) {
            response.setResponseHeader(headerName, headerValue);
        }

        @Override
        public void writeFullResponseBody(final byte[] data) throws HttpApiImplException {
            if (data == null || data.length == 0) {
                response.writeFullResponseBody(data);
                return;
            }
            response.setResponseHeader(CONTENT_ENCODING, GZIP);
            response.writeFullResponseBody(gzip(data, level));
        }

        @Override
        public void send() throws HttpApiImplException {
            response.send();
        }
    }
}

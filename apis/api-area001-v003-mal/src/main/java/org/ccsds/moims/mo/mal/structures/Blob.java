/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO MAL Java API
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
package org.ccsds.moims.mo.mal.structures;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.Cleaner;
import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.Arrays;
import org.ccsds.moims.mo.mal.MALDecoder;
import org.ccsds.moims.mo.mal.MALEncoder;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.TypeId;

/**
 * Class representing MAL Blob type.
 */
public class Blob implements Attribute {

    private static final long serialVersionUID = Attribute.BLOB_SHORT_FORM;
    private static final int T_BUFFER_SIZE = 4096;
    private static final Cleaner TEMPORARY_FILES = Cleaner.create();
    private byte[] value;
    private int length;
    private String uvalue;
    private URL urlValue;
    private transient Cleaner.Cleanable temporaryFile;

    /**
     * Default constructor.
     */
    public Blob() {
        this.value = null;
        this.uvalue = null;
        this.length = 0;
    }

    /**
     * Byte array constructor, does not copy the passed array. The byte array
     * should not be modified after the constructor has been called. If the byte
     * array is modified after the constructor has been called then the Blob
     * behaviour is unspecified.
     *
     * @param value Byte array to be wrapped.
     * @throws java.lang.IllegalArgumentException If the argument is null.
     */
    public Blob(final byte[] value) throws java.lang.IllegalArgumentException {
        this.value = value;
        this.uvalue = null;
        this.length = value.length;
    }

    /**
     * URL constructor. The resource identified by the URL should not be
     * modified until the method ‘detach’ is called. If the resource identified
     * by the URL is modified after the constructor has been called then the
     * Blob behaviour is unspecified.
     *
     * @param sourceUrl Source URL.
     * @throws java.lang.IllegalArgumentException If the argument is null.
     */
    public Blob(final String sourceUrl) throws java.lang.IllegalArgumentException {
        this.value = null;
        this.length = 0;
        this.uvalue = sourceUrl;
        urlValue = null;
    }

    /**
     * File constructor. The resource identified by the file should not be
     * modified until the method ‘detach’ is called. If the resource identified
     * by the file is modified after the constructor has been called then the
     * Blob behaviour is unspecified.
     *
     * @param file Source file.
     * @throws java.lang.IllegalArgumentException If the argument is null.
     */
    public Blob(final File file) throws java.lang.IllegalArgumentException {
        if (file == null) {
            throw new IllegalArgumentException("The file argument cannot be null!");
        }
        this.value = null;
        this.length = 0;
        this.uvalue = file.toURI().toString();
        this.urlValue = null;
    }

    /**
     * Creates a Blob that owns a temporary file. The file is deleted when
     * {@link #release()} is called, otherwise once the Blob has been garbage
     * collected, and at the latest when the JVM exits normally. Content that
     * must outlive the Blob shall be copied out of the file.
     *
     * @param file The temporary file.
     * @return The Blob.
     * @throws java.lang.IllegalArgumentException If the argument is null.
     */
    public static Blob ofTemporaryFile(final File file) throws java.lang.IllegalArgumentException {
        final Blob blob = new Blob(file);
        file.deleteOnExit();
        blob.temporaryFile = TEMPORARY_FILES.register(blob, file::delete);
        return blob;
    }

    /**
     * Deletes the temporary file owned by this Blob, if any. The Blob content
     * is no longer readable afterwards. Has no effect on other Blobs.
     */
    public void release() {
        if (temporaryFile != null) {
            temporaryFile.clean();
        }
    }

    @Override
    public Element createElement() {
        return new Blob();
    }

    /**
     * The method indicates whether the Blob is attached to a URL or not.
     *
     * @return TRUE if the Blob is attached to a URL otherwise FALSE.
     */
    public boolean isURLBased() {
        return uvalue != null;
    }

    /**
     * Return the value of this Blob as a byte array. If the Blob contains a URL
     * then the designated content is loaded and copied in the returned byte
     * array. The returned byte array should not be modified. If the returned
     * byte array is modified then the Blob behaviour is unspecified.
     *
     * @return The Blob value as a byte array.
     */
    public byte[] getValue() {
        if (isURLBased()) {
            final ByteArrayOutputStream buf = new ByteArrayOutputStream();

            try {
                final byte[] b = new byte[T_BUFFER_SIZE];
                urlValue = url(uvalue);
                final InputStream is = urlValue.openStream();

                int read;
                while ((read = is.read(b)) != -1) {
                    buf.write(b, 0, read);
                }
            } catch (Exception ex) {
                ex.printStackTrace();
            }

            this.urlValue = null;
            this.uvalue = null;
            this.value = buf.toByteArray();
        }

        return value;
    }

    /**
     * Parses the URL of a URL based Blob, as a URI.
     *
     * @param spec The URL.
     * @return The URL.
     * @throws MalformedURLException If the URL is not a valid URI, or names a
     * protocol without a handler.
     */
    private static URL url(final String spec) throws MalformedURLException {
        try {
            return new java.net.URI(spec).toURL();
        } catch (URISyntaxException | IllegalArgumentException ex) {
            final MalformedURLException malformed = new MalformedURLException(
                    "Not a valid Blob URL: " + spec);
            malformed.initCause(ex);
            throw malformed;
        }
    }

    /**
     * Returns the length of the supplied array.
     *
     * @return The length.
     */
    public int getLength() {
        return length;
    }

    /**
     * Returns the content of this Blob as a stream, without loading the whole
     * content into memory. For a URL-based Blob the stream is opened lazily over
     * the designated resource; for a byte array based Blob the stream reads from
     * the wrapped array. The returned stream should be closed by the caller.
     *
     * @return The Blob content as an input stream.
     * @throws MALException if the stream could not be opened.
     */
    public InputStream getAsStream() throws MALException {
        if (isURLBased()) {
            try {
                return url(uvalue).openStream();
            } catch (IOException ex) {
                throw new MALException("The Blob URL stream could not be opened: " + uvalue, ex);
            }
        }

        return new ByteArrayInputStream((value != null) ? value : new byte[0]);
    }

    /**
     * Returns the length of the Blob content as a {@code long}, allowing lengths
     * larger than {@link Integer#MAX_VALUE}. For a URL-based Blob the length is
     * that of the designated resource; for a byte array based Blob it is the
     * length of the wrapped array.
     *
     * @return The length of the Blob content in bytes.
     * @throws MALException if the length could not be determined.
     */
    public long getLengthLong() throws MALException {
        if (isURLBased()) {
            try {
                final URL url = url(uvalue);

                if ("file".equals(url.getProtocol())) {
                    return new File(url.toURI()).length();
                }

                final long len = url.openConnection().getContentLengthLong();
                if (len < 0) {
                    throw new MALException("The Blob URL length is unknown: " + uvalue);
                }
                return len;
            } catch (IOException | URISyntaxException ex) {
                throw new MALException("The Blob URL length could not be determined: " + uvalue, ex);
            }
        }

        return (value != null) ? value.length : 0;
    }

    /**
     * Returns the URL of this Blob.
     *
     * @return The URL if URL based, otherwise NULL.
     */
    public String getURL() {
        return uvalue;
    }

    /**
     * The method detaches this Blob wrapper from the resource designated by the
     * URL when this Blob is garbaged.
     */
    public void detach() {
        if (null != urlValue) {
            urlValue = null;
        }
    }

    @Override
    public TypeId getTypeId() {
        return new TypeId(Attribute.BLOB_SHORT_FORM);
    }

    @Override
    public void encode(final MALEncoder encoder) throws MALException {
        encoder.encodeBlob(this);
    }

    @Override
    public Element decode(final MALDecoder decoder) throws MALException {
        return decoder.decodeBlob();
    }

    @Override
    public boolean equals(final Object obj) {
        if (obj == null) {
            return false;
        }
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof Blob)) {
            return false;
        }

        final Blob other = (Blob) obj;
        if ((null != uvalue) || (null != other.uvalue)) {
            return Arrays.equals(this.getValue(), other.getValue());
        }

        return Arrays.equals(this.value, other.value);
    }

    @Override
    public int hashCode() {
        if (uvalue != null) {
            return uvalue.hashCode();
        } else {
            if (value != null) {
                return value.length;
            }
        }

        return 0;
    }

    @Override
    public String toString() {
        if (isURLBased()) {
            return "Blob(URL based, URL=" + uvalue + ")";
        } else {
            if (value == null) {
                return "Blob(buffer based, value = null)";
            } else {
                return "Blob(buffer based, length=" + value.length + ")";
            }
        }
    }
}

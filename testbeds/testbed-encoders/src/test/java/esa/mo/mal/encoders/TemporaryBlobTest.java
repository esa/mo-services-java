/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Transport Framework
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
package esa.mo.mal.encoders;

import java.io.File;
import org.ccsds.moims.mo.mal.structures.Blob;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/**
 * Checks that the temporary file owned by a Blob is deleted on release and
 * once the Blob is garbage collected.
 */
public class TemporaryBlobTest {

    private static final long GC_TIMEOUT_MS = 10_000;

    @Test
    public void releaseDeletesFile() throws Exception {
        final File tmp = File.createTempFile("mal-blob-test-", ".bin");
        final Blob blob = Blob.ofTemporaryFile(tmp);
        assertEquals(0, blob.getLengthLong());

        blob.release();
        assertFalse("Released file still exists", tmp.exists());
        blob.release();
    }

    @Test
    public void garbageCollectionDeletesFile() throws Exception {
        final File tmp = File.createTempFile("mal-blob-test-", ".bin");
        Blob.ofTemporaryFile(tmp);

        final long deadline = System.currentTimeMillis() + GC_TIMEOUT_MS;
        while (tmp.exists() && System.currentTimeMillis() < deadline) {
            System.gc();
            Thread.sleep(50);
        }
        assertFalse("File of a collected Blob still exists", tmp.exists());
    }

    @Test
    public void plainFileBlobKeepsFile() throws Exception {
        final File file = File.createTempFile("mal-blob-test-", ".bin");
        try {
            new Blob(file).release();
            assertTrue("A file not owned by the Blob was deleted", file.exists());
        } finally {
            file.delete();
        }
    }
}

/* ----------------------------------------------------------------------------
 * Copyright (C) 2027      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO MPD services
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
package esa.mo.services.mpd.util;

import esa.mo.services.mpd.provider.OrderManagementProviderServiceImpl;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.IdentifierList;
import org.ccsds.moims.mo.mal.structures.ObjectIdentity;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mpd.OrderFailedException;
import org.ccsds.moims.mo.mpd.structures.DeliveryMethodEnum;
import org.ccsds.moims.mo.mpd.structures.Product;
import org.ccsds.moims.mo.mpd.structures.StandingOrder;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeNoException;

/**
 * Tests that the products are only delivered into the delivery directory of the
 * provider, whatever the consumer asks for.
 */
public class FileTransferManagerTest {

    private static final String PROPERTY = "esa.mo.services.mpd.delivery.directory";
    private static final byte[] BODY = new byte[]{1, 2, 3};

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private File delivery;
    private File outside;

    @Before
    public void setUp() throws IOException {
        delivery = folder.newFolder("delivery");
        outside = folder.newFolder("outside");
        System.setProperty(PROPERTY, delivery.getAbsolutePath());
    }

    @After
    public void tearDown() {
        System.clearProperty(PROPERTY);
    }

    @Test
    public void deliversIntoTheDeliveryDirectory() throws IOException {
        assertTrue(deliver(delivery, "product"));
        assertArrayEquals(BODY, Files.readAllBytes(new File(delivery, "product").toPath()));
    }

    @Test
    public void deliversIntoASubdirectory() throws IOException {
        File subdirectory = new File(delivery, "user1");
        assertTrue(subdirectory.mkdir());
        assertTrue(deliver(subdirectory, "product"));
        assertArrayEquals(BODY, Files.readAllBytes(new File(subdirectory, "product").toPath()));
    }

    @Test
    public void replacesAnExistingFile() throws IOException {
        Path file = new File(delivery, "product").toPath();
        Files.write(file, new byte[]{9, 9, 9, 9, 9});
        assertTrue(deliver(delivery, "product"));
        assertArrayEquals(BODY, Files.readAllBytes(file));
    }

    @Test
    public void refusesADirectoryOutside() {
        assertRefused(outside.getAbsolutePath());
    }

    @Test
    public void refusesADirectoryThatGoesUp() {
        assertRefused(delivery.getAbsolutePath() + "/../outside");
    }

    @Test
    public void refusesADirectoryWithTheSameStartOfTheName() throws IOException {
        assertRefused(folder.newFolder("delivery-of-another").getAbsolutePath());
    }

    @Test
    public void refusesALinkThatLeadsOutside() {
        Path link = new File(delivery, "link").toPath();
        createLink(link, outside.toPath());
        assertRefused(link.toString());
    }

    @Test
    public void refusesAMissingDirectory() {
        File missing = new File(delivery, "missing");
        assertRefused(missing.getAbsolutePath());
        assertFalse(missing.exists());
    }

    @Test
    public void refusesEverythingWithoutADeliveryDirectory() {
        System.clearProperty(PROPERTY);
        assertRefused(delivery.getAbsolutePath());
    }

    /**
     * A consumer must not find out which directories exist on the provider.
     */
    @Test
    public void doesNotTellIfADirectoryOutsideExists() {
        IOException existing = assertThrows(IOException.class,
                () -> new FileTransferManager(uri(outside.getAbsolutePath())).connect());
        IOException missing = assertThrows(IOException.class,
                () -> new FileTransferManager(uri(outside.getAbsolutePath() + "2")).connect());
        assertEquals(existing.getMessage(), missing.getMessage());
    }

    @Test
    public void refusesAFilenameThatIsAPath() {
        assertFalse(deliver(delivery, "../outside/product"));
        assertFalse(deliver(delivery, "subdirectory/../product"));
        assertFalse(deliver(delivery, new File(outside, "product").getAbsolutePath()));
        assertFalse(deliver(delivery, ".."));
        assertFalse(deliver(delivery, "."));
        assertFalse(deliver(delivery, ""));
        assertFalse(deliver(delivery, "product\0"));
        assertEquals(0, outside.list().length);
        assertEquals(0, delivery.list().length);
    }

    @Test
    public void doesNotWriteThroughALink() throws IOException {
        Path target = new File(outside, "target").toPath();
        Files.write(target, new byte[]{9});
        createLink(new File(delivery, "product").toPath(), target);
        assertFalse(deliver(delivery, "product"));
        assertArrayEquals(new byte[]{9}, Files.readAllBytes(target));
    }

    @Test
    public void refusesAStandingOrderForADirectoryOutside() {
        StandingOrder order = new StandingOrder(null, new Identifier("user"), null, null,
                DeliveryMethodEnum.FILETRANSFER, uri(outside.getAbsolutePath()), null);
        assertThrows(OrderFailedException.class,
                () -> new OrderManagementProviderServiceImpl().submitStandingOrder(order, null));
    }

    private void assertRefused(String directory) {
        FileTransferManager manager = new FileTransferManager(uri(directory));
        assertThrows(IOException.class, () -> manager.connect());
        assertFalse(manager.executeTransfer(product(), "product"));
        assertEquals(0, outside.list().length);
    }

    private static boolean deliver(File directory, String filename) {
        return new FileTransferManager(uri(directory.getAbsolutePath())).executeTransfer(product(), filename);
    }

    private static URI uri(String directory) {
        return new URI("file://" + directory);
    }

    private static Product product() {
        IdentifierList domain = new IdentifierList();
        domain.add(new Identifier("domain"));
        return new Product(new ObjectIdentity(domain, new Identifier("key"), new UInteger(1)), null, new Blob(BODY));
    }

    /**
     * Creates a symbolic link, or skips the test where this is not possible,
     * such as on Windows without the rights for it.
     */
    private static void createLink(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException ex) {
            assumeNoException(ex);
        } catch (UnsupportedOperationException ex) {
            assumeNoException(ex);
        }
    }
}

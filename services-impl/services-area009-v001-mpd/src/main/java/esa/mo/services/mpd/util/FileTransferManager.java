/* ----------------------------------------------------------------------------
 * Copyright (C) 2024      European Space Agency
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

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.apache.commons.net.ftp.FTP;
import org.apache.commons.net.ftp.FTPClient;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mpd.structures.Product;

/**
 * The FileTransferManager class is responsible for transferring files based on
 * the defined orders.
 * <p>
 * The consumer chooses where its products are delivered, so the files are only
 * written inside the delivery directory of the provider, which is set with the
 * property {@link #PROP_DELIVERY_DIRECTORY}. Without it, no files are delivered.
 */
public class FileTransferManager {

    /**
     * The property with the delivery directory: products are only delivered as
     * files into this directory and its subdirectories.
     */
    public static final String PROP_DELIVERY_DIRECTORY = "esa.mo.services.mpd.delivery.directory";

    private static final Logger LOGGER = Logger.getLogger(FileTransferManager.class.getName());

    private static final String FILE_SCHEME = "file://";

    private final URI deliverTo;

    /**
     * Constructor.
     *
     * @param deliverTo The target URI to deliver the file.
     */
    public FileTransferManager(URI deliverTo) {
        this.deliverTo = deliverTo;
    }

    /**
     * Checks that the target is inside the delivery directory of this provider.
     * The file system is not accessed for a target outside of it, so a consumer
     * cannot find out which directories exist.
     *
     * @throws IOException if files cannot be delivered to the target.
     */
    public void checkTarget() throws IOException {
        if (deliverTo.getValue().startsWith(FILE_SCHEME)) {
            getTargetPath();
        }
    }

    /**
     * Connect to the target.
     *
     * @throws IOException if target could not be reached.
     */
    public void connect() throws IOException {
        if (deliverTo.getValue().startsWith(FILE_SCHEME)) {
            getTargetDirectory();
        }
    }

    /**
     * Performs the product transfer for the selected product and filename.
     *
     * @param product The product to be transferred.
     * @param filename The filename of the stored file.
     * @return True if the transfer was successful, false otherwise.
     */
    public boolean executeTransfer(Product product, String filename) {
        String location = deliverTo.getValue(); // URI

        if (location.startsWith(FILE_SCHEME)) {
            return fileInternal(product, filename);
        }

        if (location.startsWith("scp://")) {
            LOGGER.log(Level.WARNING, "The selected protocol is not supported: scp");
            return false;
        }

        LOGGER.log(Level.WARNING, "The selected protocol is not supported! For location: {0}", location);
        return false;
    }

    private boolean fileInternal(Product product, String filename) {
        try {
            Path directory = getTargetDirectory();
            Path file = getFile(directory, filename);

            if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                LOGGER.log(Level.WARNING, "The file already exists! The file will be overridden.");
            }

            byte[] productBody = product.getProductBody().getValue();
            productBody = (productBody == null) ? new byte[0] : productBody;
            // A link with the name of the product could lead out of the directory
            Files.write(file, productBody, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
            LOGGER.log(Level.INFO, "The file was successfully written.");
            return true;
        } catch (IOException ex) {
            LOGGER.log(Level.SEVERE, "The file could not be created!", ex);
            return false;
        }
    }

    private static Path getDeliveryDirectory() throws IOException {
        String directory = System.getProperty(PROP_DELIVERY_DIRECTORY);

        if (directory == null || directory.trim().isEmpty()) {
            throw new IOException("The delivery of files is disabled! To enable it, set the property: "
                    + PROP_DELIVERY_DIRECTORY);
        }

        return toPath(directory.trim());
    }

    private Path getTargetPath() throws IOException {
        Path target = toPath(deliverTo.getValue().substring(FILE_SCHEME.length()));

        if (!target.startsWith(getDeliveryDirectory())) {
            throw new IOException("The target is not inside the delivery directory!");
        }

        return target;
    }

    private Path getTargetDirectory() throws IOException {
        Path target = getTargetPath();

        if (!Files.isDirectory(target)) {
            throw new IOException("The directory does not exist!");
        }

        // The links are followed here, as they can lead out of the directory
        Path directory = target.toRealPath();

        if (!directory.startsWith(getDeliveryDirectory().toRealPath())) {
            throw new IOException("The target is not inside the delivery directory!");
        }

        return directory;
    }

    private static Path getFile(Path directory, String filename) throws IOException {
        try {
            Path file = directory.resolve(filename).normalize();

            if (directory.equals(file.getParent()) && file.getFileName().toString().equals(filename)) {
                return file;
            }
        } catch (InvalidPathException ex) {
            throw new IOException("The filename is not valid!", ex);
        }

        throw new IOException("The filename must not contain a path!");
    }

    private static Path toPath(String location) throws IOException {
        try {
            return new File(location).toPath().toAbsolutePath().normalize();
        } catch (InvalidPathException ex) {
            throw new IOException("The path is not valid!", ex);
        }
    }

    @Deprecated
    private boolean deliverProductsRemotely(Product product, URI deliverTo, String filename) {
        FTPClient ftpClient = new FTPClient();
        boolean deliverySuccess = true;

        try {
            // Extract the FTP credentials and address from the URI
            String rootURI = deliverTo.getRootURI('/', 0);
            String server = deliverTo.getValue();
            int port = 21;  // Default FTP port 21
            String username = "anonymous";
            String password = "";

            // Connect to the FTP server
            ftpClient.connect(server, port);
            boolean login = ftpClient.login(username, password);

            if (!login) {
                System.out.println("Failed to login to the FTP server.");
                return false;
            }

            ftpClient.enterLocalPassiveMode();
            ftpClient.setFileType(FTP.BINARY_FILE_TYPE);

            // Loop through the products in matchedProducts
            byte[] blob = product.getProductBody().getValue();

            try (InputStream byteArrayInputStream = new ByteArrayInputStream(blob)) {
                // Upload file to the FTP server
                boolean uploaded = ftpClient.storeFile(filename, byteArrayInputStream);

                if (!uploaded) {
                    System.out.println("Failed to upload file: " + filename);
                    deliverySuccess = false;
                }
            } catch (IOException e) {
                System.out.println("Error uploading file: " + filename);
                e.printStackTrace();
                deliverySuccess = false;
            }

            // Logout and disconnect from FTP server
            ftpClient.logout();
        } catch (IOException e) {
            e.printStackTrace();
            deliverySuccess = false;
        } finally {
            try {
                if (ftpClient.isConnected()) {
                    ftpClient.disconnect();
                }
            } catch (IOException e) {
                e.printStackTrace();
            }
        }

        return deliverySuccess;
    }
}

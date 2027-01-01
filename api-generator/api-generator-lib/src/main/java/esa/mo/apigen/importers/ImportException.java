/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO API Generator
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
package esa.mo.apigen.importers;

/**
 * Thrown when a source cannot be read at all - malformed XML, an unreadable stream.
 * <p>
 * Semantic problems are not reported this way: importers are lenient by design, and
 * anything wrong with the content of an otherwise well-formed source is left to the
 * linker and the validator, so that a user sees every problem at once rather than one
 * per run.
 */
public class ImportException extends Exception {

    private static final long serialVersionUID = 1L;

    /**
     * The line with the error, or 0 if it is not known.
     */
    private final int line;

    public ImportException(String message) {
        this(message, 0);
    }

    public ImportException(String message, Throwable cause) {
        this(message, 0, cause);
    }

    /**
     * @param message What is wrong, and where.
     * @param line The line with the error, counted from 1, or 0 if it is not known.
     */
    public ImportException(String message, int line) {
        super(message);
        this.line = line;
    }

    /**
     * @param message What is wrong, and where.
     * @param line The line with the error, counted from 1, or 0 if it is not known.
     * @param cause The exception that revealed it.
     */
    public ImportException(String message, int line, Throwable cause) {
        super(message, cause);
        this.line = line;
    }

    /**
     * @return the line with the error, counted from 1, or 0 if it is not known. An editor
     * uses it to show the place.
     */
    public int getLine() {
        return line;
    }
}

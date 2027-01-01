/* ----------------------------------------------------------------------------
 * Copyright (C) 2027      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : ESA MO Navigator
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
package esa.mo.navigator.mospec;

import esa.mo.apigen.exporters.ExportException;
import esa.mo.apigen.exporters.mospec.MOSpecExporter;
import esa.mo.apigen.exporters.xml.SchemaValidation;
import esa.mo.apigen.exporters.xml.XmlExporter;
import esa.mo.apigen.importers.ImportException;
import esa.mo.apigen.importers.mospec.MOSpecImporter;
import esa.mo.apigen.importers.xml.XmlImporter;
import esa.mo.apigen.model.Area;
import esa.mo.apigen.model.Service;
import esa.mo.apigen.model.SourceRef;
import esa.mo.apigen.model.Specification;
import esa.mo.apigen.model.docs.Diagram;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Converts the text of a specification between XML and MOSpec.
 * <p>
 * MOSpec text has only the name of each diagram, and not its drawing. The drawings are
 * therefore taken from the XML text that the MOSpec text will replace.
 */
public final class SpecificationConverter {

    private static final SourceRef XML = new SourceRef("XML", null);
    private static final SourceRef MOSPEC = new SourceRef("MOSpec", null);

    private SpecificationConverter() {
    }

    /**
     * Converts a specification from XML to MOSpec.
     *
     * @param xml The specification in XML.
     * @return the specification in MOSpec.
     * @throws ImportException if the XML cannot be read.
     */
    public static String toMOSpec(String xml) throws ImportException {
        return new MOSpecExporter().toText(readXML(xml));
    }

    /**
     * Converts a specification from MOSpec to XML.
     * <p>
     * If the XML does not satisfy its schema, then this is only logged: the editor must not
     * lose the work on a specification that is unfinished.
     *
     * @param mospec The specification in MOSpec.
     * @param currentXML The current XML of the specification, which has the drawings of the
     * diagrams. It is only read if the MOSpec text has diagrams.
     * @return the specification in XML.
     * @throws ImportException if the MOSpec text cannot be read, or if it has a diagram
     * without a drawing in the current XML.
     * @throws ExportException if the specification cannot be written in XML.
     */
    public static String toXML(String mospec, String currentXML)
            throws ImportException, ExportException {
        Specification spec = new MOSpecImporter().read(mospec, MOSPEC);
        List<Diagram> diagrams = diagramsOf(spec);

        if (!diagrams.isEmpty()) {
            addDrawings(diagrams, currentXML);
        }

        String xml = new XmlExporter(false).toXml(spec);
        String problem = SchemaValidation.check(xml, spec.getSchemaVersion());

        if (problem != null) {
            Logger.getLogger(SpecificationConverter.class.getName()).log(Level.WARNING,
                    "The XML does not satisfy its schema: {0}", problem);
        }

        return xml;
    }

    private static Specification readXML(String xml) throws ImportException {
        return new XmlImporter().read(new StringReader(xml), XML);
    }

    private static void addDrawings(List<Diagram> diagrams, String currentXML)
            throws ImportException {
        Map<String, String> drawings = new HashMap<>();

        for (Diagram diagram : diagramsOf(readXML(currentXML))) {
            drawings.put(diagram.getName(), diagram.getSvg());
        }

        for (Diagram diagram : diagrams) {
            String drawing = drawings.get(diagram.getName());

            if (drawing == null) {
                int line = diagram.getLocation().getLine();
                throw new ImportException("MOSpec:" + line + ": the diagram '" + diagram.getName()
                        + "' is not in the XML, which must have its drawing", line);
            }

            diagram.setSvg(drawing);
        }
    }

    private static List<Diagram> diagramsOf(Specification spec) {
        List<Diagram> diagrams = new ArrayList<>();

        for (Area area : spec.getAreas()) {
            diagrams.addAll(area.getDocumentation().getDiagrams());

            for (Service service : area.getServices()) {
                diagrams.addAll(service.getDocumentation().getDiagrams());

                if (service.getCom() != null) {
                    diagrams.addAll(service.getCom().getDocumentation().getDiagrams());
                }
            }
        }

        return diagrams;
    }
}

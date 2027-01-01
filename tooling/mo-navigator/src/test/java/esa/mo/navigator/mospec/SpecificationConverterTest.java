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

import esa.mo.apigen.exporters.xml.XmlExporter;
import esa.mo.apigen.importers.ImportException;
import esa.mo.apigen.importers.mospec.MOSpecImporter;
import esa.mo.apigen.model.SourceRef;
import esa.mo.apigen.model.Specification;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Tests the conversion between the XML tab and the MOSpec tab of the editor, and the
 * templates of the auto-completion.
 */
public class SpecificationConverterTest {

    private static final Path STANDARDS = Paths.get("..", "..", "xml-service-specifications",
            "xml-ccsds-mo-standards", "src", "main", "resources", "xml");

    private static String read(String name) throws IOException {
        return Files.readString(STANDARDS.resolve(name));
    }

    /**
     * Converts to MOSpec and back twice: the first time settles the layout of the XML, and
     * the second time must not change anything.
     */
    private static void assertSurvives(String name) throws Exception {
        String original = read(name);
        String mospec = SpecificationConverter.toMOSpec(original);
        String xml = SpecificationConverter.toXML(mospec, original);
        assertEquals(mospec, SpecificationConverter.toMOSpec(xml));
        assertEquals(xml, SpecificationConverter.toXML(mospec, xml));
    }

    @Test
    public void filesOfBothSchemaVersionsAreConverted() throws Exception {
        assertSurvives("area001-v003-MAL.xml");
        assertSurvives("area004-v001-Monitor-and-Control.xml");
        assertSurvives("area004-v002-Monitor-and-Control.xml");
    }

    @Test
    public void drawingsAreTakenFromTheXml() throws Exception {
        String original = read("area004-v001-Monitor-and-Control.xml");
        String mospec = SpecificationConverter.toMOSpec(original);
        assertTrue(mospec.contains("diagram "));
        assertFalse(mospec.contains("rect x="));

        String xml = SpecificationConverter.toXML(mospec, original);
        assertEquals(original.split("rect x=", -1).length, xml.split("rect x=", -1).length);
    }

    @Test
    public void diagramWithoutDrawingIsRefused() throws Exception {
        String original = read("area004-v001-Monitor-and-Control.xml");
        String mospec = SpecificationConverter.toMOSpec(original);
        String renamed = mospec.replaceFirst("diagram \\S+", "diagram Unknown");
        int line = renamed.substring(0, renamed.indexOf("diagram Unknown")).split("\n", -1).length;

        try {
            SpecificationConverter.toXML(renamed, original);
            fail("The diagram has no drawing");
        } catch (ImportException ex) {
            assertEquals(line, ex.getLine());
            assertTrue(ex.getMessage(), ex.getMessage().contains("Unknown"));
        }
    }

    /**
     * The specifications of the NanoSat MO Framework declare the v001 schema, but use the
     * documentation of operations and the subscription keys of v003.
     */
    @Test
    public void constructsOfTheOtherSchemaVersionAreKept() throws Exception {
        String mospec = "specification [v001]\n\narea Test [200.1]\n\nservice Test [1] {\n"
                + "capability [1] {\n"
                + "doc \"Requirements\" [1] \"\"\"\n    The provider shall work.\n\"\"\"\n"
                + "pubsub monitor [1] (Identifier key)\n\t-> (Long? value)\n}\n}\n";
        String xml = SpecificationConverter.toXML(mospec, "");
        assertTrue(xml, xml.contains("subscriptionKeys"));
        assertTrue(xml, xml.contains("The provider shall work."));
        assertEquals(xml, SpecificationConverter.toXML(SpecificationConverter.toMOSpec(xml), xml));
    }

    @Test
    public void errorInMOSpecHasItsLine() throws Exception {
        try {
            SpecificationConverter.toXML("specification [v003]\n\narea Test [200.1]\n\nservice {\n", "");
            fail("The service has no name");
        } catch (ImportException ex) {
            assertEquals(5, ex.getLine());
        }
    }

    @Test
    public void errorInXmlHasItsLine() throws Exception {
        try {
            SpecificationConverter.toMOSpec("<mal:specification "
                    + "xmlns:mal=\"http://www.ccsds.org/schema/ServiceSchema-v003\">\n\n"
                    + "<mal:area name=\"Test\"></mal:wrong>\n");
            fail("The XML is not well-formed");
        } catch (ImportException ex) {
            assertEquals(3, ex.getLine());
        }
    }

    @Test
    public void templatesAreValidMOSpec() throws Exception {
        String start = "specification [v003]\n\narea Test [200.1]\n\n";
        String service = "service Test [1] {\n\tcapability [1] {\n";
        String end = "\t}\n}\n";

        for (String template : new String[]{MOSpecCompletions.SERVICE_1,
            MOSpecCompletions.SERVICE_2, MOSpecCompletions.COMPOSITE,
            MOSpecCompletions.ENUMERATION, MOSpecCompletions.ERROR}) {
            assertValid(start + template);
        }

        for (String template : new String[]{MOSpecCompletions.SEND, MOSpecCompletions.SUBMIT,
            MOSpecCompletions.REQUEST, MOSpecCompletions.INVOKE, MOSpecCompletions.PROGRESS,
            MOSpecCompletions.PUBSUB_1, MOSpecCompletions.PUBSUB_2}) {
            Specification spec = assertValid(start + service + template + end);
            assertEquals(1, spec.getAreas().get(0).getServices().get(0)
                    .getCapabilitySets().get(0).getOperations().size());
        }

        // Only the v001 schema has COM
        String startV001 = start.replace("v003", "v001") + "service Test [1] {\n";
        assertValid(startV001 + MOSpecCompletions.COM + "}\n");
        assertValid(startV001 + "com {\nobjects {\n" + MOSpecCompletions.OBJECT
                + "}\nevents {\n" + MOSpecCompletions.EVENT + "}\n}\n}\n");
    }

    private static Specification assertValid(String mospec) throws Exception {
        String xml = SpecificationConverter.toXML(mospec, "");
        Specification spec = new MOSpecImporter().read(mospec, new SourceRef("template", null));
        new XmlExporter().toXml(spec); // Refuses what does not satisfy the schema
        // Every part of the documentation must be at its place, and none may be lost
        assertEquals(mospec.split("<what-it-", -1).length, xml.split("&lt;what-it-", -1).length);
        return spec;
    }
}

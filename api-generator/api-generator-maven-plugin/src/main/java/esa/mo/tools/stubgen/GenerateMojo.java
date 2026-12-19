/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Service Stub Generator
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
package esa.mo.tools.stubgen;

import java.io.File;
import java.io.IOException;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

/**
 * The {@code generate} goal: runs the {@link StubGenerator} in a Maven build.
 */
@Mojo(name = "generate", defaultPhase = LifecyclePhase.GENERATE_SOURCES, threadSafe = true)
public class GenerateMojo extends AbstractMojo {

    /**
     * The directory for XML files
     */
    @Parameter(defaultValue = "${basedir}/src/main/xml", required = true)
    protected File xmlDirectory;
    /**
     * The directory for XML reference files
     */
    @Parameter(defaultValue = "${basedir}/src/main/xml-ref", required = true)
    protected File xmlRefDirectory;
    /**
     * The working directory to create the generated java source files.
     */
    @Parameter(defaultValue = "${project.build.directory}/generated-sources/stub", required = true)
    protected File outputDirectory;
    /**
     * The target language to create.
     */
    @Parameter
    protected String[] targetLanguages;
    /**
     * Force generation
     */
    @Parameter(defaultValue = "false")
    protected boolean forceGeneration;

    @Override
    public void execute() throws MojoExecutionException {
        final StubGenerator generator = StubGenerator.createStubGenerator(
                xmlDirectory, xmlRefDirectory, outputDirectory);
        generator.setTargetLanguages(targetLanguages);
        generator.setForceGeneration(forceGeneration);
        generator.setLog(new StubGenerator.Log() {
            @Override
            public void info(final String message) {
                getLog().info(message);
            }

            @Override
            public void warn(final String message) {
                getLog().warn(message);
            }

            @Override
            public void error(final String message) {
                getLog().error(message);
            }
        });

        try {
            generator.generate();
        } catch (IOException ex) {
            throw new MojoExecutionException(ex.getMessage(), ex);
        }
    }
}

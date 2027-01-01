/* ----------------------------------------------------------------------------
 * Copyright (C) 2023      European Space Agency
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
package esa.mo.navigator;

import esa.mo.apigen.exporters.ExportException;
import esa.mo.apigen.importers.ImportException;
import esa.mo.navigator.mospec.MOSpecCompletions;
import esa.mo.navigator.mospec.SpecificationConverter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Font;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.MouseWheelEvent;
import java.awt.event.MouseWheelListener;
import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.KeyStroke;
import javax.swing.text.BadLocationException;
import org.fife.ui.autocomplete.AbstractCompletionProvider;
import org.fife.ui.autocomplete.AutoCompletion;
import org.fife.ui.autocomplete.CompletionProvider;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;
import org.fife.ui.rsyntaxtextarea.SyntaxScheme;
import org.fife.ui.rsyntaxtextarea.Token;
import org.fife.ui.rsyntaxtextarea.folding.Fold;
import org.fife.ui.rtextarea.RTextScrollPane;

/**
 * The AreaTabbedPane class contains three tabs for a certain file. These tabs
 * contain respectively the XML view, the MOSpec view, and the Book generator
 * tab.
 *
 * @author Cesar Coelho
 */
public class AreaTabbedPane extends JTabbedPane {

    private final static String DEFAULT_TEMP_DIR = "_temp";
    private final static String DEFAULT_DOCX_DIR = "_docx";
    private final static JLabel LABEL_GENERATING = new JLabel("Generating...");
    private final static JLabel LABEL_ERROR_GENERATION = new JLabel("The file could not be generated!");
    private final JButton openButton = new JButton("Open Folder");

    private final RTextScrollPane textEditorXML;
    private final RTextScrollPane textEditorMOSpec;
    private final String filepath;

    public AreaTabbedPane(String filepath) {
        this.filepath = filepath;
        JPanel panelXML = new JPanel();
        JPanel panelMOSpec = new JPanel();
        JPanel panelDocs = new JPanel();
        textEditorXML = createTextEditorXML(panelXML);
        textEditorMOSpec = createTextEditorMOSpec(panelMOSpec);

        try {
            String test = FileSupport.readFile(filepath); // Loads a file
            textEditorXML.getTextArea().setText(test);
            textEditorXML.getTextArea().setCaretPosition(0);
        } catch (IOException ex) {
            Logger.getLogger(AreaTabbedPane.class.getName()).log(
                    Level.SEVERE, "The file could not be read!", ex);
        }

        JButton buttonA = this.createButtonA(textEditorXML, textEditorMOSpec);
        JButton buttonB = this.createButtonB(textEditorMOSpec, textEditorXML);

        panelXML.setLayout(new BorderLayout());
        panelXML.add(buttonA, BorderLayout.NORTH);
        panelXML.add(textEditorXML, BorderLayout.CENTER);

        panelMOSpec.setLayout(new BorderLayout());
        panelMOSpec.add(buttonB, BorderLayout.NORTH);
        panelMOSpec.add(textEditorMOSpec, BorderLayout.CENTER);

        JButton generateDocs = createButtonDocs(textEditorXML, panelDocs);
        panelDocs.add(generateDocs);

        this.add("XML View", panelXML);
        this.add("MOSpec View", panelMOSpec);
        this.add("Generate Documents", panelDocs);
    }

    private JButton createButtonA(RTextScrollPane textEditorFrom, RTextScrollPane textEditorTo) {
        JButton buttonA = new JButton("Convert to MOSpec");
        buttonA.addActionListener(new ConvertXMLToMOSpec(textEditorFrom, textEditorTo));
        return buttonA;
    }

    private JButton createButtonB(RTextScrollPane textEditorFrom, RTextScrollPane textEditorTo) {
        JButton buttonB = new JButton("Convert to XML");
        buttonB.addActionListener(new ConvertMOSpecToXML(textEditorFrom, textEditorTo));
        return buttonB;
    }

    private JButton createButtonDocs(RTextScrollPane textEditorFrom, JPanel panel) {
        final JButton buttonB = new JButton("Generate Word document");
        buttonB.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                panel.remove(openButton);
                panel.remove(LABEL_ERROR_GENERATION);
                panel.add(LABEL_GENERATING);
                panel.revalidate();
                panel.repaint();

                Thread t1 = generateDocumentThread(textEditorFrom, panel);
                t1.start();
            }
        });

        return buttonB;
    }

    private Thread generateDocumentThread(final RTextScrollPane textEditorFrom, final JPanel panel) {
        return new Thread() {
            @Override
            public void run() {
                long timestamp = System.currentTimeMillis();
                String timeStamp = new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date());
                String userDir = System.getProperty("user.dir");
                String sourFolder = userDir + File.separator + DEFAULT_TEMP_DIR + File.separator + timeStamp;
                String destFolder = userDir + File.separator + DEFAULT_DOCX_DIR;

                try {
                    final File folder = new File(sourFolder);
                    folder.mkdirs();

                    // Output the edited XML file in a temporary folder...
                    String tempFilePath = sourFolder + File.separator + timeStamp + "_temp.xml";
                    String text = textEditorFrom.getTextArea().getText();
                    FileSupport.writeFile(tempFilePath, text);

                    Generation.generateDocuments(folder, new File(destFolder));

                    openButton.addActionListener((new ActionListener() {
                        @Override
                        public void actionPerformed(ActionEvent e) {
                            try {
                                Desktop.getDesktop().open(new File(destFolder));
                            } catch (IOException ex) {
                                Logger.getLogger(AreaTabbedPane.class.getName()).log(
                                        Level.SEVERE, "The folder could not be opened!", ex);
                            }
                        }
                    }));

                    panel.remove(LABEL_GENERATING);
                    panel.add(openButton);
                    panel.revalidate();
                    panel.repaint();

                    timestamp = System.currentTimeMillis() - timestamp;
                    Logger.getLogger(AreaTabbedPane.class.getName()).log(Level.INFO,
                            "Success! Generated the Book in " + timestamp + " miliseconds! "
                            + "Location:\n >> " + destFolder, text);
                } catch (Exception ex) {
                    panel.remove(LABEL_GENERATING);
                    panel.add(LABEL_ERROR_GENERATION);
                    Logger.getLogger(AreaTabbedPane.class.getName()).log(
                            Level.SEVERE, "(2) Something went wrong...", ex);
                }

            }
        };
    }

    private RTextScrollPane createTextEditorXML(JPanel panelXML) {
        RSyntaxTextArea textArea = new RSyntaxTextArea(20, 60);
        textArea.setSyntaxEditingStyle(SyntaxConstants.SYNTAX_STYLE_XML);
        textArea.setCodeFoldingEnabled(true);
        displayFindTextAreaOnPanel(textArea, panelXML);
        RTextScrollPane pane = new RTextScrollPane(textArea);
        addZoomingToScrollPane(pane);
        return pane;
    }

    private RTextScrollPane createTextEditorMOSpec(JPanel panelMOSpec) {
        RSyntaxTextArea textArea = new RSyntaxTextArea(20, 60);
        textArea.setSyntaxEditingStyle(SyntaxConstants.SYNTAX_STYLE_JAVA);
        //textArea.setSyntaxEditingStyle(SyntaxConstants..SYNTAX_STYLE_CPLUSPLUS);
        textArea.setCodeFoldingEnabled(true);
        SyntaxScheme scheme = textArea.getSyntaxScheme();
        //scheme.setStyle(Token.COMMENT_DOCUMENTATION, new Style(Color.blue));
        scheme.setStyle(Token.COMMENT_DOCUMENTATION, scheme.getStyle(Token.COMMENT_EOL));
        textArea.revalidate();
        displayFindTextAreaOnPanel(textArea, panelMOSpec);

        RTextScrollPane textPane = new RTextScrollPane(textArea);
        addZoomingToScrollPane(textPane);
        CompletionProvider provider = MOSpecCompletions.createProvider();
        AutoCompletion ac = new AutoCompletion(provider);
        ac.install(textArea);
        ac.setAutoCompleteEnabled(true);

        ac.setAutoActivationEnabled(true);
        ac.setAutoActivationDelay(100);
        ac.setAutoCompleteSingleChoices(false);
        ac.setParameterAssistanceEnabled(false);
        // Better yet, do this in createCompletionProvider() to avoid casting...
        ((AbstractCompletionProvider) provider).setAutoActivationRules(true, null);

        return textPane;
    }

    private static void addZoomingToScrollPane(final RTextScrollPane scrollPane) {
        MouseWheelListener listener = new MouseWheelListener() {
            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                if (e.isControlDown()) {
                    Font font = scrollPane.getTextArea().getFont();
                    // Is it zooming in or zooming out?
                    float diff = (e.getWheelRotation() < 0) ? 1.0f : -1.0f;
                    float size = font.getSize() + diff;
                    scrollPane.getTextArea().setFont(font.deriveFont(size));
                }
            }
        };

        scrollPane.addMouseWheelListener(listener);
    }

    private static void displayFindTextAreaOnPanel(final RSyntaxTextArea textArea, final JPanel panel) {
        final SearchToolbar toolbar = new SearchToolbar(textArea);
        final AtomicBoolean isvisible = new AtomicBoolean(false);
        toolbar.init();

        AbstractAction ctrlFAction = new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (!isvisible.get()) {
                    panel.add(toolbar, BorderLayout.SOUTH);
                    isvisible.set(true);
                }
                toolbar.requestFocusOnSearchField();
                toolbar.getSearchField().selectAll();
                panel.revalidate();
                panel.repaint();
            }
        };

        AbstractAction escAction = new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (isvisible.get()) {
                    toolbar.find("", true); // Remove the highlight from the text
                    panel.remove(toolbar);
                    isvisible.set(false);
                    textArea.requestFocus();
                }
                panel.revalidate();
                panel.repaint();
            }
        };

        String actionNameFind = "ctrl find";
        String actionNameEsc = "esc";
        textArea.getActionMap().put(actionNameFind, ctrlFAction);
        textArea.getActionMap().put(actionNameEsc, escAction);
        toolbar.getSearchField().getActionMap().put(actionNameEsc, escAction);

        textArea.getInputMap().put(KeyStroke.getKeyStroke("control F"), actionNameFind);
        textArea.getInputMap().put(KeyStroke.getKeyStroke("ESCAPE"), actionNameEsc);
        toolbar.getSearchField().getInputMap().put(KeyStroke.getKeyStroke("ESCAPE"), actionNameEsc);
    }

    public String getFilepath() {
        return filepath;
    }

    public String getXMLText() {
        return textEditorXML.getTextArea().getText();
    }

    private static class ConvertMOSpecToXML implements ActionListener {

        private final RTextScrollPane textEditorFrom;
        private final RTextScrollPane textEditorTo;

        public ConvertMOSpecToXML(RTextScrollPane textEditorFrom, RTextScrollPane textEditorTo) {
            this.textEditorFrom = textEditorFrom;
            this.textEditorTo = textEditorTo;
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            String text = textEditorFrom.getTextArea().getText();
            String currentXML = textEditorTo.getTextArea().getText();

            try {
                textEditorTo.getTextArea().setText(SpecificationConverter.toXML(text, currentXML));
                textEditorTo.getTextArea().setCaretPosition(0);
                textEditorFrom.getTextArea().removeAllLineHighlights();
            } catch (ImportException ex) {
                showError(ex, textEditorFrom);
            } catch (ExportException ex) {
                Logger.getLogger(AreaTabbedPane.class.getName()).log(
                        Level.WARNING, "The MOSpec could not be converted to XML!", ex);
            }
        }
    }

    private static class ConvertXMLToMOSpec implements ActionListener {

        private final RTextScrollPane textEditorFrom;
        private final RTextScrollPane textEditorTo;

        public ConvertXMLToMOSpec(RTextScrollPane textEditorFrom, RTextScrollPane textEditorTo) {
            this.textEditorFrom = textEditorFrom;
            this.textEditorTo = textEditorTo;
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            String text = textEditorFrom.getTextArea().getText();

            try {
                textEditorTo.getTextArea().setText(SpecificationConverter.toMOSpec(text));
                textEditorTo.getTextArea().setCaretPosition(0);
                textEditorFrom.getTextArea().removeAllLineHighlights();
            } catch (ImportException ex) {
                showError(ex, textEditorFrom);
            }
        }
    }

    /**
     * Logs the error, and highlights its line if the line is known.
     */
    private static void showError(ImportException ex, RTextScrollPane editor) {
        Logger.getLogger(AreaTabbedPane.class.getName()).log(
                Level.WARNING, "The text could not be converted!", ex);
        editor.getTextArea().removeAllLineHighlights();

        if (ex.getLine() > 0) {
            highlightLine(ex.getLine(), editor);
        }
    }

    public static void highlightLine(int lineNumber, RTextScrollPane editor) {
        int lineIndex = lineNumber - 1;

        try {
            RSyntaxTextArea rsta = (RSyntaxTextArea) editor.getTextArea();

            // Find the line with the fold to highlight the complete Fold
            ArrayList<Integer> linesToHighlight = new ArrayList<>();

            // Find all lines above
            for (int i = lineIndex; i > 0; i--) {
                Fold fold = rsta.getFoldManager().getFoldForLine(i);
                linesToHighlight.add(i);

                if (fold != null) {
                    break;
                }
            }

            // Find all lines below
            for (int i = lineIndex + 1; i < rsta.getLineCount(); i++) {
                Fold fold = rsta.getFoldManager().getFoldForLine(i);

                if (fold != null) {
                    break;
                }

                linesToHighlight.add(i);
            }

            for (Integer line : linesToHighlight) {
                rsta.addLineHighlight(line, Color.PINK);
            }

            rsta.revalidate();
            rsta.repaint();
        } catch (BadLocationException ex1) {
            Logger.getLogger(AreaTabbedPane.class.getName()).log(Level.SEVERE,
                    "The line number does not exist: " + lineIndex, ex1);
        }
    }
}

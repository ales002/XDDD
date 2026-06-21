import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.*;
import javafx.scene.text.Font;
import javafx.stage.Stage;

import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.LineNumberFactory;
import org.fxmisc.richtext.model.StyleSpans;
import org.fxmisc.richtext.model.StyleSpansBuilder;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class IdeApp extends Application {
    
    private TreeItem<String> rootItem;

    // Main Components
    private BorderPane mainWindow;
    private TabPane editorTabs;
    private VBox terminalConsolePanel;
    
    // UI State
    private int currentFontSize = 14; 
    
    // Unified Terminal State
    private TextArea terminalArea;
    private boolean isTerminalVisible = true;
    private int promptPosition = 0;
    private List<String> commandHistory = new ArrayList<>();
    private int historyPointer = 0;
    private boolean isProcessRunning = false;
    
    // Decoupled Directories
    private final String workspaceDirectory = System.getProperty("user.dir");
    private String terminalDirectory = System.getProperty("user.dir");
    private final File sessionFile = new File(workspaceDirectory, ".ide_session.txt");

    // =================================================================================
    // --- SYNTAX ENGINE ROUTER ---
    // =================================================================================
    
    // Shared Patterns
    private static final String FUNCTION_PATTERN = "\\b([A-Za-z0-9_]+)(?=\\s*\\()"; 
    private static final String NUMBER_PATTERN = "\\b\\d+(\\.\\d+)?\\b";
    private static final String STRING_PATTERN = "\"([^\"\\\\]|\\\\.)*\"";
    private static final String COMMENT_PATTERN = "//[^\n]*|/\\*(.|\\R)*?\\*/";
    
    // Notice the (?m) which ensures #include highlights even if it's not line 1!
    private static final String PREPROCESSOR_PATTERN = "(?m)^#[a-zA-Z]+\\b"; 

    // 1. JAVA REGEX
    private static final Pattern JAVA_PATTERN = Pattern.compile(
            "(?<COMMENT>" + COMMENT_PATTERN + ")"
            + "|(?<STRING>" + STRING_PATTERN + ")"
            + "|(?<CONTROL>\\b(if|else|for|while|do|switch|case|default|return|break|continue|try|catch|finally|throw|throws)\\b)"
            + "|(?<MODIFIER>\\b(public|private|protected|static|final|abstract|class|interface|enum|extends|implements|new|void|import|package|this|super)\\b)"
            + "|(?<TYPE>\\b(int|char|boolean|double|float|long|short|byte|String|Object)\\b)"
            + "|(?<FUNCTION>" + FUNCTION_PATTERN + ")"
            + "|(?<NUMBER>" + NUMBER_PATTERN + ")"
    );

    // 2. C++ REGEX
    private static final Pattern CPP_PATTERN = Pattern.compile(
            "(?<COMMENT>" + COMMENT_PATTERN + ")"
            + "|(?<STRING>" + STRING_PATTERN + ")"
            + "|(?<PREPROCESSOR>" + PREPROCESSOR_PATTERN + ")"
            + "|(?<CONTROL>\\b(if|else|for|while|do|switch|case|default|return|break|continue|try|catch|throw|goto)\\b)"
            + "|(?<MODIFIER>\\b(class|struct|namespace|using|public|private|protected|virtual|override|const|inline|template|typename|new|delete|auto)\\b)"
            + "|(?<TYPE>\\b(int|char|bool|double|float|long|short|void|std|string|vector)\\b)"
            + "|(?<FUNCTION>" + FUNCTION_PATTERN + ")"
            + "|(?<NUMBER>" + NUMBER_PATTERN + ")"
    );

    // 3. PYTHON REGEX
    private static final Pattern PYTHON_PATTERN = Pattern.compile(
            "(?<COMMENT>#[^\n]*)"
            + "|(?<STRING>\"\"\"(.|\\R)*?\"\"\"|'''(.|\\R)*?'''|\"([^\"\\\\]|\\\\.)*\"|'([^'\\\\]|\\\\.)*')"
            + "|(?<CONTROL>\\b(if|elif|else|for|while|break|continue|return|try|except|finally|raise|with|yield|pass)\\b)"
            + "|(?<MODIFIER>\\b(def|class|import|from|as|global|nonlocal|lambda)\\b)"
            + "|(?<TYPE>\\b(int|float|str|bool|list|dict|set|tuple|None|True|False)\\b)"
            + "|(?<FUNCTION>" + FUNCTION_PATTERN + ")"
            + "|(?<NUMBER>" + NUMBER_PATTERN + ")"
    );

    @Override
    public void start(Stage primaryStage) {
        mainWindow = new BorderPane();
        mainWindow.setStyle("-fx-base: #1e1e1e; -fx-control-inner-background: #1e1e1e; -fx-background: #1e1e1e; -fx-focus-color: transparent;");

        editorTabs = new TabPane();
        editorTabs.setStyle("-fx-tab-min-height: 28px;");
        mainWindow.setCenter(editorTabs);

        TreeView<String> fileExplorerTree = buildFileExplorerTree();
        mainWindow.setLeft(fileExplorerTree);

        terminalConsolePanel = buildTerminalConsolePanel();
        mainWindow.setBottom(terminalConsolePanel);

        Scene scene = new Scene(mainWindow, 1100, 750);
        scene.getStylesheets().add(getClass().getResource("/ide.css").toExternalForm());

        scene.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.isControlDown()) {
                if (e.getCode() == KeyCode.BACK_QUOTE) {
                    toggleTerminal();
                    e.consume();
                } else if (e.getCode() == KeyCode.S) {
                    saveActiveTab();
                    e.consume();
                } else if (e.getCode() == KeyCode.EQUALS || e.getCode() == KeyCode.PLUS) {
                    changeFontSize(2); 
                    e.consume();
                } else if (e.getCode() == KeyCode.MINUS) {
                    changeFontSize(-2); 
                    e.consume();
                }
            }
        });

        primaryStage.setTitle("JavaFX IDE");
        primaryStage.setScene(scene);
        primaryStage.show();

        restoreSession();
    }

    private void changeFontSize(int delta) {
        currentFontSize += delta;
        if (currentFontSize < 8) currentFontSize = 8;
        if (currentFontSize > 48) currentFontSize = 48;

        for (Tab tab : editorTabs.getTabs()) {
            if (tab.getContent() instanceof CodeArea) {
                ((CodeArea) tab.getContent()).setStyle("-fx-font-size: " + currentFontSize + "px;");
            }
        }
    }

    private String readFileContent(String absolutePath) {
        try {
            return Files.readString(Paths.get(absolutePath));
        } catch (IOException e) {
            return "// Error reading file: " + e.getMessage();
        }
    }

    private void saveActiveTab() {
        Tab activeTab = editorTabs.getSelectionModel().getSelectedItem();
        if (activeTab != null && activeTab.getUserData() != null) {
            String path = (String) activeTab.getUserData();
            if (path.equals("welcome_screen")) return;

            CodeArea editor = (CodeArea) activeTab.getContent();
            try {
                Files.writeString(Paths.get(path), editor.getText());
                String currentTitle = activeTab.getText();
                if (currentTitle.endsWith(" •")) {
                    activeTab.setText(currentTitle.substring(0, currentTitle.length() - 2));
                }
            } catch (IOException e) {
                System.err.println("Failed to save: " + e.getMessage());
            }
        }
    }

    private void saveSession() {
        try (PrintWriter writer = new PrintWriter(new FileWriter(sessionFile))) {
            for (Tab tab : editorTabs.getTabs()) {
                String path = (String) tab.getUserData();
                if (path != null && !path.equals("welcome_screen")) {
                    writer.println(path);
                }
            }
        } catch (IOException e) {
            System.err.println("Could not save session: " + e.getMessage());
        }
    }

    private void restoreSession() {
        boolean hasTabs = false;
        if (sessionFile.exists()) {
            try (BufferedReader br = new BufferedReader(new FileReader(sessionFile))) {
                String line;
                while ((line = br.readLine()) != null) {
                    File file = new File(line);
                    if (file.exists() && file.isFile()) {
                        openNewTab(file.getName(), file.getAbsolutePath(), readFileContent(file.getAbsolutePath()));
                        hasTabs = true;
                    }
                }
            } catch (IOException e) {
                System.err.println("Could not read session: " + e.getMessage());
            }
        }
        
        if (!hasTabs) {
            openNewTab("Welcome.cpp", "welcome_screen", "// Welcome to your new IDE.\n\n// - Press Ctrl + ` to toggle the terminal.\n// - Press Ctrl + = or Ctrl + - to zoom text.\n\n#include <iostream>\n\nint main() {\n    std::cout << \"Hello World\";\n    return 0;\n}");
        }
    }

    private TreeView<String> buildFileExplorerTree() {
        File rootFile = new File(workspaceDirectory);
        rootItem = new TreeItem<>(rootFile.getName());
        rootItem.setExpanded(true); 

        refreshTree();

        TreeView<String> treeView = new TreeView<>(rootItem);
        treeView.setPrefWidth(250);
        treeView.setStyle("-fx-background-color: #252526; -fx-control-inner-background: #252526;");

        treeView.setCellFactory(tv -> new TreeCell<String>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null || getTreeItem() == null) {
                    setText(null);
                    setGraphic(null);
                    setStyle("-fx-background-color: transparent;");
                } else {
                    setText(item);
                    File file = new File(getFullPath(getTreeItem()));
                    if (file.isDirectory()) {
                        setStyle("-fx-text-fill: #569cd6; -fx-background-color: transparent;"); 
                    } else {
                        setStyle("-fx-text-fill: #cccccc; -fx-background-color: transparent;"); 
                    }
                }
            }
        });

        treeView.setOnMouseClicked(event -> {
            if (event.getClickCount() == 2) {
                TreeItem<String> item = treeView.getSelectionModel().getSelectedItem();
                
                if (item != null && item.getParent() != null) {
                    File clickedFile = new File(getFullPath(item));
                    if (clickedFile.exists() && clickedFile.isFile()) {
                        openNewTab(item.getValue(), clickedFile.getAbsolutePath(), readFileContent(clickedFile.getAbsolutePath()));
                    }
                }
            }
        });

        return treeView;
    }

    private void saveExpandedState(TreeItem<String> item, Set<String> expandedPaths, String path) {
        if (item != null && item.isExpanded()) {
            expandedPaths.add(path);
            for (TreeItem<String> child : item.getChildren()) {
                saveExpandedState(child, expandedPaths, path + "/" + child.getValue());
            }
        }
    }

    private void restoreExpandedState(TreeItem<String> item, Set<String> expandedPaths, String path) {
        if (item != null && expandedPaths.contains(path)) {
            item.setExpanded(true);
            for (TreeItem<String> child : item.getChildren()) {
                restoreExpandedState(child, expandedPaths, path + "/" + child.getValue());
            }
        }
    }

    private void refreshTree() {
        Set<String> expandedPaths = new HashSet<>();
        if (rootItem != null) {
            saveExpandedState(rootItem, expandedPaths, rootItem.getValue());
        }

        rootItem.getChildren().clear();
        rootItem.setValue(new File(workspaceDirectory).getName()); 
        populateTree(new File(workspaceDirectory), rootItem);

        restoreExpandedState(rootItem, expandedPaths, rootItem.getValue());
    }

    private void populateTree(File dir, TreeItem<String> parentNode) {
        File[] files = dir.listFiles();
        if (files != null) {
            java.util.Arrays.sort(files, (a, b) -> {
                if (a.isDirectory() && !b.isDirectory()) return -1;
                if (!a.isDirectory() && b.isDirectory()) return 1;
                return a.getName().compareToIgnoreCase(b.getName());
            });

            for (File file : files) {
                TreeItem<String> node = new TreeItem<>(file.getName());
                parentNode.getChildren().add(node);
                
                if (file.isDirectory()) {
                    populateTree(file, node); 
                }
            }
        }
    }

    private String getFullPath(TreeItem<String> item) {
        StringBuilder pathBuilder = new StringBuilder(item.getValue());
        TreeItem<String> current = item.getParent();
        
        while (current != null) {
            if (current.getParent() == null) {
                pathBuilder.insert(0, workspaceDirectory + File.separator);
            } else {
                pathBuilder.insert(0, current.getValue() + File.separator);
            }
            current = current.getParent();
        }
        return pathBuilder.toString();
    }

    private String getFileExtension(String fileName) {
        int dotIndex = fileName.lastIndexOf('.');
        if (dotIndex > 0 && dotIndex < fileName.length() - 1) {
            return fileName.substring(dotIndex + 1).toLowerCase();
        }
        return ""; 
    }

    private StyleSpans<Collection<String>> computeHighlighting(String text, String extension) {
        Pattern activePattern;
        
        switch (extension) {
            case "java":
                activePattern = JAVA_PATTERN;
                break;
            case "py":
                activePattern = PYTHON_PATTERN;
                break;
            case "cpp":
            case "c":
            case "h":
            case "hpp":
            default: 
                activePattern = CPP_PATTERN;
                break;
        }

        Matcher matcher = activePattern.matcher(text);
        int lastKwEnd = 0;
        StyleSpansBuilder<Collection<String>> spansBuilder = new StyleSpansBuilder<>();
        
        while(matcher.find()) {
            String styleClass =
                    matcher.group("COMMENT") != null ? "comment" :
                    matcher.group("STRING") != null ? "string" :
                    (matcher.pattern() == CPP_PATTERN && matcher.group("PREPROCESSOR") != null) ? "preprocessor" :
                    matcher.group("CONTROL") != null ? "control" :
                    matcher.group("MODIFIER") != null ? "modifier" :
                    matcher.group("TYPE") != null ? "type" :
                    matcher.group("FUNCTION") != null ? "function" :
                    matcher.group("NUMBER") != null ? "number" :
                    "default"; 

            spansBuilder.add(Collections.emptyList(), matcher.start() - lastKwEnd);
            spansBuilder.add(Collections.singleton(styleClass), matcher.end() - matcher.start());
            lastKwEnd = matcher.end();
        }
        spansBuilder.add(Collections.emptyList(), text.length() - lastKwEnd);
        return spansBuilder.create();
    }

    private void openNewTab(String fileName, String absolutePath, String textContent) {
        for (Tab existingTab : editorTabs.getTabs()) {
            if (absolutePath.equals(existingTab.getUserData())) {
                editorTabs.getSelectionModel().select(existingTab);
                return; 
            }
        }

        Tab tab = new Tab(fileName);
        tab.setUserData(absolutePath); 
        tab.setOnClosed(e -> saveSession()); 
        
        CodeArea codeEditor = new CodeArea();
        codeEditor.setParagraphGraphicFactory(LineNumberFactory.get(codeEditor));
        codeEditor.replaceText(0, 0, textContent);
        
        codeEditor.setStyle("-fx-font-size: " + currentFontSize + "px;");
        
        String fileExtension = getFileExtension(fileName);
        
        codeEditor.textProperty().addListener((obs, oldText, newText) -> {
            codeEditor.setStyleSpans(0, computeHighlighting(newText, fileExtension));
            
            if (oldText != null && !oldText.isEmpty() && !oldText.equals(newText)) {
                if (!tab.getText().endsWith(" •")) {
                    tab.setText(tab.getText() + " •");
                }
            }
        });
        
        codeEditor.setStyleSpans(0, computeHighlighting(textContent, fileExtension));

        tab.setContent(codeEditor);
        editorTabs.getTabs().add(tab);
        editorTabs.getSelectionModel().select(tab);
        
        saveSession(); 
    }

    private VBox buildTerminalConsolePanel() {
        VBox panel = new VBox();
        panel.setPrefHeight(220);
        panel.setStyle("-fx-border-color: #444444; -fx-border-width: 1 0 0 0;");

        terminalArea = new TextArea();
        terminalArea.setFont(Font.font("Monospaced", 13));
        terminalArea.setStyle("-fx-text-fill: #cccccc; -fx-control-inner-background: #1e1e1e; -fx-focus-color: transparent; -fx-faint-focus-color: transparent;");
        terminalArea.setWrapText(true);
        VBox.setVgrow(terminalArea, Priority.ALWAYS);

        appendPrompt();

        terminalArea.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (isProcessRunning) {
                e.consume(); 
                return;
            }

            int caret = terminalArea.getCaretPosition();

            if (caret < promptPosition && !e.getCode().isArrowKey() && !e.getCode().isModifierKey()) {
                terminalArea.positionCaret(terminalArea.getLength());
            }

            if (e.getCode() == KeyCode.BACK_SPACE || e.getCode() == KeyCode.LEFT) {
                if (terminalArea.getCaretPosition() <= promptPosition) {
                    e.consume(); 
                }
            } else if (e.getCode() == KeyCode.UP) {
                e.consume();
                if (historyPointer > 0) {
                    historyPointer--;
                    replaceTerminalInput(commandHistory.get(historyPointer));
                }
            } else if (e.getCode() == KeyCode.DOWN) {
                e.consume();
                if (historyPointer < commandHistory.size() - 1) {
                    historyPointer++;
                    replaceTerminalInput(commandHistory.get(historyPointer));
                } else if (historyPointer == commandHistory.size() - 1) {
                    historyPointer++;
                    replaceTerminalInput(""); 
                }
            } else if (e.getCode() == KeyCode.ENTER) {
                e.consume();
                String command = terminalArea.getText().substring(promptPosition).trim();
                terminalArea.appendText("\n");

                if (!command.isEmpty()) {
                    commandHistory.add(command);
                    historyPointer = commandHistory.size();
                }
                executeCommand(command);
            }
        });

        panel.getChildren().add(terminalArea);
        return panel;
    }

    private void replaceTerminalInput(String text) {
        terminalArea.replaceText(promptPosition, terminalArea.getLength(), text);
        terminalArea.positionCaret(terminalArea.getLength());
    }

    private void appendPrompt() {
        String dirName = new File(terminalDirectory).getName();
        terminalArea.appendText(dirName + " $ ");
        promptPosition = terminalArea.getLength();
        terminalArea.positionCaret(promptPosition);
    }

    private void executeCommand(String command) {
        if (command == null || command.isEmpty()) {
            appendPrompt();
            return;
        }

        if (command.equals("clear")) {
            terminalArea.clear();
            appendPrompt();
            return;
        }

        if (command.startsWith("cd ")) {
            String target = command.substring(3).trim();
            File newDir = new File(terminalDirectory, target);
            try {
                newDir = newDir.getCanonicalFile();
                if (newDir.exists() && newDir.isDirectory()) {
                    terminalDirectory = newDir.getAbsolutePath();
                    refreshTree(); 
                } else {
                    terminalArea.appendText("cd: " + target + ": No such file or directory\n");
                }
            } catch (Exception ex) {
                terminalArea.appendText("Error resolving path.\n");
            }
            appendPrompt();
            return;
        }

        isProcessRunning = true;
        
        new Thread(() -> {
            try {
                ProcessBuilder builder = new ProcessBuilder();
                boolean isWindows = System.getProperty("os.name").toLowerCase().startsWith("windows");
                if (isWindows) {
                    builder.command("cmd.exe", "/c", command);
                } else {
                    builder.command("bash", "-c", command);
                }

                builder.directory(new File(terminalDirectory));
                builder.redirectErrorStream(true); 
                
                Process process = builder.start();
                BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
                
                String line;
                StringBuilder output = new StringBuilder();
                while ((line = reader.readLine()) != null) {
                    output.append(line).append("\n");
                }

                process.waitFor();

                Platform.runLater(() -> {
                    if (output.length() > 0) {
                        terminalArea.appendText(output.toString());
                    }
                    refreshTree(); 
                    isProcessRunning = false;
                    appendPrompt();
                    terminalArea.setScrollTop(Double.MAX_VALUE); 
                });

            } catch (Exception ex) {
                Platform.runLater(() -> {
                    terminalArea.appendText("Error: " + ex.getMessage() + "\n");
                    isProcessRunning = false;
                    appendPrompt();
                    terminalArea.setScrollTop(Double.MAX_VALUE);
                });
            }
        }).start();
    }

    private void toggleTerminal() {
        if (isTerminalVisible) {
            mainWindow.setBottom(null);
        } else {
            mainWindow.setBottom(terminalConsolePanel);
            Platform.runLater(() -> terminalArea.requestFocus());
        }
        isTerminalVisible = !isTerminalVisible;
    }

    public static void main(String[] args) {
        launch(args);
    }
}
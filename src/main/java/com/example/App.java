package com.example;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.io.ByteArrayInputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.util.Duration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

public class App {

    private static final int HOOK_PORT = 3000;
    private static final int QR_DISPLAY_SECONDS = 20;
    private static final int QR_IMAGE_SIZE = 200;
    private static final int MAX_FRAME_BYTES = 5 * 1024 * 1024;
    private static final String DEFAULT_TOKEN = "secret";
    private static final Path PAIR_FILE = Path.of("src", "backend", "pairing.json");
    private static final Path PREVIEW_SCRIPT = Path.of("src", "backend", "camera_preview.py");
    private static final Path TEST_SCRIPT = Path.of("src", "backend", "eye_tracker_test.py");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @FXML
    private StackPane cameraPreviewContainer;

    @FXML
    private ImageView cameraPreiview;

    @FXML
    private Button hideCameraBtn;

    @FXML
    private Button iPhoneBtn;

    @FXML
    private Button showQrBtn;

    @FXML
    private ImageView qrPreview;

    @FXML
    private Label qrCountdownLabel;

    @FXML
    private Button startBtn;

    @FXML
    private Label statusLabel;

    @FXML
    private Label pomodoroPhaseLabel;

    @FXML
    private Label pomodoroTimeLabel;

    @FXML
    private ProgressBar pomodoroProgressBar;

    @FXML
    private Button pomodoroStartPauseBtn;

    @FXML
    private Button pomodoroResetBtn;

    @FXML
    private Button pomodoroSkipBtn;

    @FXML
    private Label workDurationLabel;

    @FXML
    private Slider workDurationSlider;

    @FXML
    private Label restDurationLabel;

    @FXML
    private Slider restDurationSlider;

    @FXML
    private Label pomodoroSessionsLabel;

    private Timeline qrTimer;
    private Timeline pomodoroTimeline;
    private PomodoroTimer pomodoroTimer;
    private boolean qrVisible = false;
    private boolean cameraVisible = false;
    private volatile boolean running = false;
    private volatile Process previewProcess;
    private volatile Process sessionProcess;
    private Thread previewThread;

    @FXML
    public void initialize() {
        cameraPreviewContainer.setVisible(false);
        cameraPreviewContainer.setManaged(false);
        cameraPreiview.setVisible(false);
        cameraPreiview.setManaged(false);
        hideCameraBtn.setText("Show Preview");
        startBtn.setText("Start Session");
        statusLabel.setText("");

        initializePomodoroTimer();
    }

    @FXML
    void toggleCamera(ActionEvent event) {
        if (cameraVisible) {
            stopCameraPreview();
            setPreviewVisible(false);
            return;
        }

        if (startCameraPreview()) {
            setPreviewVisible(true);
        }
    }

    @FXML
    void openQRSettings(ActionEvent event) {
        Stage owner = (Stage) iPhoneBtn.getScene().getWindow();
        Stage popup = new Stage();
        popup.initOwner(owner);
        popup.initModality(Modality.APPLICATION_MODAL);
        popup.setTitle("Connect iPhone - Pairing Token");
        popup.setResizable(false);

        Label promptLabel = new Label("Set your custom pairing token:");
        TextField tokenField = new TextField(loadToken());
        tokenField.setPromptText("Enter pairing token");
        tokenField.setPrefWidth(260);

        Label statusLabel = new Label();
        statusLabel.setStyle("-fx-text-fill: #c62828;");
        statusLabel.setWrapText(true);

        Button saveButton = new Button("Save Token");
        Button saveAndShowQrButton = new Button("Save & Show QR");
        Button cancelButton = new Button("Cancel");

        saveButton.setOnAction(e -> {
            String newToken = tokenField.getText().trim();
            if (newToken.isEmpty()) {
                statusLabel.setText("Token cannot be empty.");
                return;
            }
            if (saveToken(newToken, statusLabel)) {
                popup.close();
            }
        });

        saveAndShowQrButton.setDefaultButton(true);
        saveAndShowQrButton.setOnAction(e -> {
            String newToken = tokenField.getText().trim();
            if (newToken.isEmpty()) {
                statusLabel.setText("Token cannot be empty.");
                return;
            }
            if (saveToken(newToken, statusLabel)) {
                popup.close();
                displayQrCode(newToken);
            }
        });

        cancelButton.setCancelButton(true);
        cancelButton.setOnAction(e -> popup.close());

        HBox buttons = new HBox(10, saveAndShowQrButton, saveButton, cancelButton);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        VBox root = new VBox(12, promptLabel, tokenField, statusLabel, buttons);
        root.setPadding(new Insets(18));
        root.setPrefWidth(340);

        popup.setScene(new Scene(root));
        popup.showAndWait();
    }

    @FXML
    void showQRCode(ActionEvent event) {
        if (qrVisible) {
            hideQrCode();
            return;
        }
        displayQrCode(loadToken());
    }

    @FXML
    void startSession(ActionEvent event) {
        if (sessionProcess != null) {
            stopSession();
            return;
        }

        try {
            Process process = launchScriptProcess(TEST_SCRIPT);
            sessionProcess = process;
            startBtn.setText("Stop Session");
            StringBuilder sessionError = new StringBuilder();
            Thread errorReader = startErrorReader(process, sessionError);
            Thread monitor = new Thread(() -> {
                int exitCode = -1;
                try {
                    exitCode = process.waitFor();
                    errorReader.join();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                final int finalExitCode = exitCode;
                Platform.runLater(() -> {
                    if (sessionProcess == process) {
                        sessionProcess = null;
                        startBtn.setText("Start Session");
                        if (finalExitCode != 0) {
                            showStatus("Session error (exit " + finalExitCode + "): "
                                    + summarizeError(sessionError));
                        }
                    }
                });
            }, "session-process-monitor");
            monitor.setDaemon(true);
            monitor.start();
        } catch (IOException e) {
            System.err.println("Failed to launch test session: " + e.getMessage());
            showStatus("Session error: " + e.getMessage());
            startBtn.setText("Start Session");
        }
    }

    @FXML
    void togglePomodoro(ActionEvent event) {
        pomodoroTimer.toggleStartPause();
        if (pomodoroTimer.getState() == PomodoroTimer.State.RUNNING) {
            pomodoroTimeline.play();
        } else {
            pomodoroTimeline.pause();
        }
        updatePomodoroUI();
    }

    @FXML
    void resetPomodoro(ActionEvent event) {
        pomodoroTimeline.stop();
        pomodoroTimer.reset();
        updatePomodoroUI();
    }

    @FXML
    void skipPomodoroPhase(ActionEvent event) {
        pomodoroTimeline.stop();
        pomodoroTimer.skipPhase();
        updatePomodoroUI();
    }

    public void shutdown() {
        stopSession();
        stopCameraPreview();
        if (qrTimer != null) {
            qrTimer.stop();
        }
        if (pomodoroTimeline != null) {
            pomodoroTimeline.stop();
        }
    }

    private void initializePomodoroTimer() {
        pomodoroTimer = new PomodoroTimer();

        workDurationSlider.setMin(PomodoroTimer.MIN_WORK_MINUTES);
        workDurationSlider.setMax(PomodoroTimer.MAX_WORK_MINUTES);
        workDurationSlider.setValue(PomodoroTimer.DEFAULT_WORK_MINUTES);

        restDurationSlider.setMin(PomodoroTimer.MIN_REST_MINUTES);
        restDurationSlider.setMax(PomodoroTimer.MAX_REST_MINUTES);
        restDurationSlider.setValue(PomodoroTimer.DEFAULT_REST_MINUTES);

        workDurationSlider.valueProperty().addListener((obs, oldVal, newVal) -> {
            int minutes = (int) Math.round(newVal.doubleValue());
            pomodoroTimer.setWorkMinutes(minutes);
            updatePomodoroUI();
        });

        restDurationSlider.valueProperty().addListener((obs, oldVal, newVal) -> {
            int minutes = (int) Math.round(newVal.doubleValue());
            pomodoroTimer.setRestMinutes(minutes);
            updatePomodoroUI();
        });

        pomodoroTimeline = new Timeline(new KeyFrame(Duration.seconds(1), e -> onPomodoroTick()));
        pomodoroTimeline.setCycleCount(Timeline.INDEFINITE);

        updatePomodoroUI();
    }

    private void onPomodoroTick() {
        boolean transitioned = pomodoroTimer.tick();
        updatePomodoroUI();
        if (transitioned) {
            if (pomodoroTimer.getPhase() == PomodoroTimer.Phase.REST) {
                showInfoStatus("Work session complete! Time for a " + pomodoroTimer.getRestMinutes() + " min rest.");
            } else {
                showInfoStatus("Rest complete! Back to a " + pomodoroTimer.getWorkMinutes() + " min work session.");
            }
        }
    }

    private void updatePomodoroUI() {
        boolean isWork = pomodoroTimer.getPhase() == PomodoroTimer.Phase.WORK;
        pomodoroPhaseLabel.setText(isWork ? "WORK" : "REST");
        if (isWork) {
            pomodoroPhaseLabel.setStyle("-fx-font-weight: bold; -fx-text-fill: #cf222e; -fx-background-color: #ffebe9; -fx-padding: 3 10 3 10; -fx-background-radius: 12;");
        } else {
            pomodoroPhaseLabel.setStyle("-fx-font-weight: bold; -fx-text-fill: #1a7f37; -fx-background-color: #dafbe1; -fx-padding: 3 10 3 10; -fx-background-radius: 12;");
        }

        pomodoroTimeLabel.setText(pomodoroTimer.formatRemainingTime());
        pomodoroProgressBar.setProgress(pomodoroTimer.getProgress());

        PomodoroTimer.State state = pomodoroTimer.getState();
        if (state == PomodoroTimer.State.RUNNING) {
            pomodoroStartPauseBtn.setText("Pause");
        } else if (state == PomodoroTimer.State.PAUSED) {
            pomodoroStartPauseBtn.setText("Resume");
        } else {
            pomodoroStartPauseBtn.setText("Start");
        }

        workDurationLabel.setText("Work: " + pomodoroTimer.getWorkMinutes() + " min");
        restDurationLabel.setText("Rest: " + pomodoroTimer.getRestMinutes() + " min");
        pomodoroSessionsLabel.setText("Completed sessions: " + pomodoroTimer.getCompletedWorkSessions());
    }

    private void showInfoStatus(String message) {
        statusLabel.setStyle("-fx-text-fill: #0969da;");
        statusLabel.setText(message);
        statusLabel.setVisible(true);
        statusLabel.setManaged(true);
    }

    private boolean startCameraPreview() {
        try {
            previewProcess = launchPreviewProcess();
        } catch (IOException e) {
            System.err.println("Failed to launch camera preview script: " + e.getMessage());
            showStatus("Preview error: " + e.getMessage());
            return false;
        }

        running = true;
        Process process = previewProcess;
        StringBuilder previewError = new StringBuilder();
        Thread errorReader = startErrorReader(process, previewError);
        previewThread = new Thread(() -> {
            try (DataInputStream in = new DataInputStream(process.getInputStream())) {
                while (running && process.isAlive()) {
                    int length = in.readInt();
                    if (length <= 0 || length > MAX_FRAME_BYTES) {
                        continue;
                    }
                    byte[] frameBytes = new byte[length];
                    in.readFully(frameBytes);
                    Image frame = new Image(new ByteArrayInputStream(frameBytes));
                    Platform.runLater(() -> {
                        if (running) {
                            cameraPreiview.setImage(frame);
                        }
                    });
                }
            } catch (EOFException ignored) {
                // Process closed stdout normally when stopping
            } catch (IOException e) {
                if (running) {
                    System.err.println("Camera preview stream error: " + e.getMessage());
                }
            } finally {
                boolean wasRunning = running;
                int exitCode = -1;
                try {
                    exitCode = process.waitFor();
                    errorReader.join();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                final int finalExitCode = exitCode;
                final boolean finalWasRunning = wasRunning;
                Platform.runLater(() -> {
                    if (previewProcess == process) {
                        stopCameraPreview();
                        if (finalWasRunning && finalExitCode != 0) {
                            showStatus("Preview error (exit " + finalExitCode + "): "
                                    + summarizeError(previewError));
                        }
                    }
                });
            }
        }, "camera-preview-reader");
        previewThread.setDaemon(true);
        previewThread.start();
        return true;
    }

    private void stopCameraPreview() {
        running = false;
        Process process = previewProcess;
        previewProcess = null;
        if (process != null) {
            process.destroy();
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
        if (previewThread != null) {
            previewThread.interrupt();
            previewThread = null;
        }
        cameraPreiview.setImage(null);
        setPreviewVisible(false);
    }

    private Process launchPreviewProcess() throws IOException {
        return launchScriptProcess(PREVIEW_SCRIPT, "--stream", false);
    }

    private Process launchScriptProcess(Path script) throws IOException {
        return launchScriptProcess(script, null, true);
    }

    private Process launchScriptProcess(Path script, String argument) throws IOException {
        return launchScriptProcess(script, argument, true);
    }

    private Process launchScriptProcess(Path script, String argument, boolean inheritOutput) throws IOException {
        String scriptPath = resolveScript(script).toString();
        IOException lastError = null;
        for (String pythonCmd : new String[]{"python", "python3", "py"}) {
            try {
                ProcessBuilder builder = new ProcessBuilder();
                builder.command().add(pythonCmd);
                if ("py".equals(pythonCmd)) {
                    builder.command().add("-3");
                }
                builder.command().add(scriptPath);
                if (argument != null) {
                    builder.command().add(argument);
                }
                return builder
                        .redirectError(ProcessBuilder.Redirect.PIPE)
                        .redirectOutput(inheritOutput
                                ? ProcessBuilder.Redirect.INHERIT
                                : ProcessBuilder.Redirect.PIPE)
                        .start();
            } catch (IOException e) {
                lastError = e;
            }
        }
        throw lastError != null ? lastError : new IOException("No Python interpreter found");
    }

    private Thread startErrorReader(Process process, StringBuilder target) {
        Thread reader = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(
                    new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    target.append(line).append('\n');
                }
            } catch (IOException e) {
                target.append(e.getMessage()).append('\n');
            }
        }, "python-error-reader");
        reader.setDaemon(true);
        reader.start();
        return reader;
    }

    private Path resolveScript(Path script) throws IOException {
        Path currentDir = Path.of("").toAbsolutePath();
        for (Path dir = currentDir; dir != null; dir = dir.getParent()) {
            Path candidate = dir.resolve(script);
            if (Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath();
            }
        }
        throw new IOException("Could not locate script " + script + " from " + currentDir);
    }

    private void stopSession() {
        Process process = sessionProcess;
        sessionProcess = null;
        if (process != null) {
            process.destroy();
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
        startBtn.setText("Start Session");
    }

    private void setPreviewVisible(boolean visible) {
        cameraVisible = visible;
        cameraPreviewContainer.setVisible(visible);
        cameraPreviewContainer.setManaged(visible);
        cameraPreiview.setVisible(visible);
        cameraPreiview.setManaged(visible);
        hideCameraBtn.setText(visible ? "Hide Preview" : "Show Preview");
    }

    private void showStatus(String message) {
        statusLabel.setStyle("-fx-text-fill: #c62828;");
        statusLabel.setText(message);
        statusLabel.setVisible(true);
        statusLabel.setManaged(true);
    }

    private String summarizeError(StringBuilder error) {
        String text = error.toString().trim();
        if (text.isEmpty()) {
            return "Python process exited without an error message.";
        }
        return text.length() > 500 ? text.substring(0, 500) + "..." : text;
    }

    private void displayQrCode(String token) {
        String encodedToken = URLEncoder.encode(token, StandardCharsets.UTF_8);
        String pairUrl = "http://" + getLocalIp() + ":" + HOOK_PORT + "/hook?token=" + encodedToken + "&event=";

        try {
            Image qrImage = generateQrImage(pairUrl, QR_IMAGE_SIZE);
            qrPreview.setImage(qrImage);
            qrPreview.setVisible(true);
            qrPreview.setManaged(true);
            qrCountdownLabel.setVisible(true);
            qrCountdownLabel.setManaged(true);
            qrVisible = true;
            showQrBtn.setText("Hide QR Code");

            if (qrTimer != null) {
                qrTimer.stop();
            }

            final int[] secondsLeft = {QR_DISPLAY_SECONDS};
            qrCountdownLabel.setText("QR disappears in " + secondsLeft[0] + "s");

            qrTimer = new Timeline(new KeyFrame(Duration.seconds(1), e -> {
                secondsLeft[0]--;
                if (secondsLeft[0] <= 0) {
                    hideQrCode();
                } else {
                    qrCountdownLabel.setText("QR disappears in " + secondsLeft[0] + "s");
                }
            }));
            qrTimer.setCycleCount(QR_DISPLAY_SECONDS);
            qrTimer.playFromStart();

            System.out.println("Pair URL: " + pairUrl);
        } catch (WriterException e) {
            qrCountdownLabel.setText("Failed to generate QR code.");
            qrCountdownLabel.setVisible(true);
            qrCountdownLabel.setManaged(true);
            e.printStackTrace();
        }
    }

    private void hideQrCode() {
        if (qrTimer != null) {
            qrTimer.stop();
        }
        qrPreview.setImage(null);
        qrPreview.setVisible(false);
        qrPreview.setManaged(false);
        qrCountdownLabel.setText("");
        qrCountdownLabel.setVisible(false);
        qrCountdownLabel.setManaged(false);
        qrVisible = false;
        showQrBtn.setText("Show QR Code");
    }

    private String loadToken() {
        try {
            if (Files.exists(PAIR_FILE)) {
                JsonNode root = MAPPER.readTree(PAIR_FILE.toFile());
                JsonNode tokenNode = root.get("token");
                if (tokenNode != null && !tokenNode.asString().isBlank()) {
                    return tokenNode.asString();
                }
            }
        } catch (Exception e) {
            System.err.println("Failed to read pairing token: " + e.getMessage());
        }
        return DEFAULT_TOKEN;
    }

    private boolean saveToken(String token, Label statusLabel) {
        try {
            Path parent = PAIR_FILE.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            MAPPER.writeValue(PAIR_FILE.toFile(), Map.of("token", token));
            return true;
        } catch (Exception e) {
            statusLabel.setText("Could not save token: " + e.getMessage());
            return false;
        }
    }

    private Image generateQrImage(String content, int size) throws WriterException {
        Map<EncodeHintType, Object> hints = Map.of(
                EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN, 2
        );
        BitMatrix matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints);
        WritableImage image = new WritableImage(matrix.getWidth(), matrix.getHeight());
        PixelWriter writer = image.getPixelWriter();
        for (int y = 0; y < matrix.getHeight(); y++) {
            for (int x = 0; x < matrix.getWidth(); x++) {
                writer.setColor(x, y, matrix.get(x, y) ? Color.BLACK : Color.WHITE);
            }
        }
        return image;
    }

    private String getLocalIp() {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(InetAddress.getByName("10.255.255.255"), 1);
            return socket.getLocalAddress().getHostAddress();
        } catch (IOException e) {
            return "127.0.0.1";
        }
    }
}

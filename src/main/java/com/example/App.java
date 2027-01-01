package com.example;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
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

    private Timeline qrTimer;
    private boolean qrVisible = false;
    private boolean cameraVisible = true;
    private volatile boolean running = false;
    private volatile Process previewProcess;
    private Thread previewThread;

    @FXML
    public void initialize() {
        hideCameraBtn.setText("Hide Preview");
        if (startCameraPreview()) {
            startBtn.setText("Stop Session");
        }
    }

    @FXML
    void ToggleHideCamera(ActionEvent event) {
        cameraVisible = !cameraVisible;
        cameraPreviewContainer.setVisible(cameraVisible);
        cameraPreviewContainer.setManaged(cameraVisible);
        hideCameraBtn.setText(cameraVisible ? "Hide Preview" : "Show Preview");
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
    void startCamera(ActionEvent event) {
        if (!running) {
            if (startCameraPreview()) {
                startBtn.setText("Stop Session");
            }
        } else {
            stopCameraPreview();
        }
    }

    public void shutdown() {
        stopCameraPreview();
        if (qrTimer != null) {
            qrTimer.stop();
        }
    }

    private boolean startCameraPreview() {
        try {
            previewProcess = launchPreviewProcess();
        } catch (IOException e) {
            System.err.println("Failed to launch camera preview script: " + e.getMessage());
            startBtn.setText("Start Session");
            return false;
        }

        running = true;
        Process process = previewProcess;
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
                Platform.runLater(() -> {
                    if (previewProcess == process) {
                        stopCameraPreview();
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
        startBtn.setText("Start Session");
    }

    private Process launchPreviewProcess() throws IOException {
        String scriptPath = PREVIEW_SCRIPT.toAbsolutePath().toString();
        IOException lastError = null;
        for (String pythonCmd : new String[]{"python", "python3"}) {
            try {
                return new ProcessBuilder(pythonCmd, scriptPath, "--stream")
                        .redirectError(ProcessBuilder.Redirect.INHERIT)
                        .start();
            } catch (IOException e) {
                lastError = e;
            }
        }
        throw lastError != null ? lastError : new IOException("No Python interpreter found");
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

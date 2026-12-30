package com.example;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.image.ImageView;

public class App {

    @FXML
    private ImageView cameraPreiview;

    @FXML
    private Button hideCameraBtn;

    @FXML
    private Button iPhoneBtn;

    @FXML
    private Button startBtn;

    @FXML
    void ToggleHideCamera(ActionEvent event) {

    }

    @FXML
    void openQRSettings(ActionEvent event) {

    }

    @FXML
    void startCamera(ActionEvent event) {
        System.out.println("Start clicked");
        startBtn.setText("Running...");
    }

}

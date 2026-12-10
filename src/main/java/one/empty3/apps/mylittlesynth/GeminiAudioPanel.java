package one.empty3.apps.mylittlesynth;

import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import one.empty3.audio.sampler.ai.GeminiAudioAnalysisResult;
import one.empty3.audio.sampler.ai.GeminiAudioClient;
import one.empty3.audio.sampler.ai.GeminiAudioGenerationResult;
import one.empty3.audio.sampler.ai.GeminiAudioHelper;
import one.empty3.audio.sampler.ai.GeminiLiveSession;
import one.empty3.audio.sampler.core.SampleData;
import one.empty3.audio.sampler.core.WavReader;
import one.empty3.audio.sampler.io.E3AudioData;
import one.empty3.audio.sampler.io.E3AudioLoader;
import one.empty3.audio.sampler.io.E3AudioWriter;

import javax.sound.sampled.*;
import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Onglet Google Gemini AI Audio pour MyLittleSynth :
 * 1. Génération Audio / Voix (Gemini TTS -> SampleData -> .e3audio / WAV Sampler / Fourier)
 * 2. Analyse Audio Multimodale (analyse .e3audio / .wav : timbre, note MIDI racine, marqueurs)
 * 3. Session Live Bidirectionnelle (WebSocket BidiGenerateContent micro <-> voix Gemini)
 */
public class GeminiAudioPanel extends ScrollPane {

    private final App app;

    // --- API Key & Status ---
    private final PasswordField apiKeyField = new PasswordField();
    private final Label apiKeyStatusLabel = new Label();
    private final ProgressIndicator progressIndicator = new ProgressIndicator();
    private final Label statusLabel = new Label("Prêt — Entrez votre clé API Gemini ou définissez GEMINI_API_KEY.");

    // --- Section 1: AI Audio Generation (TTS) ---
    private final ComboBox<String> ttsModelCombo = new ComboBox<>();
    private final ComboBox<String> ttsVoiceCombo = new ComboBox<>();
    private final TextField styleField = new TextField();
    private final TextArea ttsPromptArea = new TextArea();
    private final ComboBox<AudioRecorderPanel.MidiNoteItem> rootNoteCombo = new ComboBox<>();
    private final Button generateBtn = new Button("Generate AI Audio");

    // --- Section 2: Audio Analysis ---
    private final ComboBox<String> analysisModelCombo = new ComboBox<>();
    private final ToggleGroup analysisSourceGroup = new ToggleGroup();
    private final RadioButton srcRecorderRb = new RadioButton("Recorder Take");
    private final RadioButton srcAiGeneratedRb = new RadioButton("Generated AI Audio");
    private final RadioButton srcFileRb = new RadioButton("File (.e3audio / .wav)");
    private final Button chooseFileBtn = new Button("Browse...");
    private final TextField analysisQuestionField = new TextField();
    private final Button analyzeBtn = new Button("Analyze Audio with Gemini");
    private final TextArea analysisOutputArea = new TextArea();
    private final Button applyToRecorderBtn = new Button("Apply Root & Markers to Recorder");

    // --- Section 3: Gemini Live API ---
    private final ComboBox<String> liveModelCombo = new ComboBox<>();
    private final ComboBox<String> liveVoiceCombo = new ComboBox<>();
    private final TextField liveSystemField = new TextField("You are a creative sound designer and music assistant.");
    private final Button liveToggleBtn = new Button("Start Live Voice Session");
    private final TextField liveTextTurnField = new TextField();
    private final Button liveSendTextBtn = new Button("Send Text");
    private final Button liveCaptureBtn = new Button("Capture AI Audio");
    private final TextArea liveLogArea = new TextArea();

    // --- Shared Preview & Integration ---
    private final Canvas waveformCanvas = new Canvas(680, 150);
    private final Button playPreviewBtn = new Button("▶ Play");
    private final Button stopPreviewBtn = new Button("■ Stop");
    private final Button saveE3AudioBtn = new Button("Save .e3audio...");
    private final Button sendToRecorderBtn = new Button("Load in Audio Recorder");
    private final Button sendToSamplerBtn = new Button("Send to WAV Sampler");
    private final Button sendToFourierBtn = new Button("Send to Fourier Engine");
    private final Label previewStatsLabel = new Label("No AI audio loaded");

    // --- State ---
    private SampleData activeSampleData;
    private String activeTitle = "Gemini-AI-Audio";
    private SampleData externalFileSample;
    private String externalFileName;
    private GeminiAudioAnalysisResult lastAnalysisResult;

    private final AtomicBoolean playingPreview = new AtomicBoolean(false);
    private SourceDataLine previewLine;
    private Thread previewThread;

    private GeminiLiveSession liveSession;
    private final AtomicBoolean liveMicStreaming = new AtomicBoolean(false);
    private TargetDataLine liveMicLine;
    private Thread liveMicThread;

    public GeminiAudioPanel(App app) {
        this.app = app;
        initUI();
    }

    private void initUI() {
        VBox root = new VBox(10);
        root.setPadding(new Insets(12));
        root.setFillWidth(true);

        // --- API Key Bar ---
        apiKeyField.setPromptText("Gemini API Key (leave blank to use GEMINI_API_KEY env var)");
        apiKeyField.setPrefWidth(340);
        refreshEnvKeyStatus();
        apiKeyField.textProperty().addListener((o, ov, nv) -> refreshEnvKeyStatus());

        progressIndicator.setVisible(false);
        progressIndicator.setPrefSize(18, 18);

        Label apiKeyLabel = new Label("Gemini API Key :");
        apiKeyLabel.setMinWidth(Region.USE_PREF_SIZE);
        apiKeyStatusLabel.setMinWidth(Region.USE_PREF_SIZE);

        HBox apiBar = new HBox(8, apiKeyLabel, apiKeyField, apiKeyStatusLabel);
        apiBar.setAlignment(Pos.CENTER_LEFT);

        statusLabel.setWrapText(true);
        statusLabel.setMaxWidth(Double.MAX_VALUE);
        statusLabel.setStyle("-fx-font-size: 12px; -fx-text-fill: #24292f;");
        HBox.setHgrow(statusLabel, Priority.ALWAYS);

        HBox statusBar = new HBox(8, progressIndicator, statusLabel);
        statusBar.setAlignment(Pos.CENTER_LEFT);

        // --- Preview & Integration Bar ---
        SamplerWizardDialog.drawWaveform(waveformCanvas, null, null,
                "Gemini AI Audio — Generate voice/sound or capture a Live session");

        playPreviewBtn.setDisable(true);
        playPreviewBtn.setOnAction(e -> startPreviewPlayback());
        stopPreviewBtn.setDisable(true);
        stopPreviewBtn.setOnAction(e -> stopPreviewPlayback());

        saveE3AudioBtn.setStyle("-fx-background-color: #1f883d; -fx-text-fill: white; -fx-font-weight: bold;");
        saveE3AudioBtn.setDisable(true);
        saveE3AudioBtn.setOnAction(e -> saveActiveAsE3Audio());

        sendToRecorderBtn.setDisable(true);
        sendToRecorderBtn.setOnAction(e -> {
            if (app != null && activeSampleData != null) {
                app.loadSampleIntoRecorder(activeSampleData, activeTitle, "GEMINI_AI");
            }
        });

        sendToSamplerBtn.setStyle("-fx-background-color: #0969da; -fx-text-fill: white; -fx-font-weight: bold;");
        sendToSamplerBtn.setDisable(true);
        sendToSamplerBtn.setOnAction(e -> {
            if (app != null && activeSampleData != null) {
                app.applyTransformedRootSample(activeSampleData, null, activeTitle + " [Gemini AI]", true);
            }
        });

        sendToFourierBtn.setStyle("-fx-background-color: #8250df; -fx-text-fill: white; -fx-font-weight: bold;");
        sendToFourierBtn.setDisable(true);
        sendToFourierBtn.setOnAction(e -> {
            if (app != null && activeSampleData != null) {
                app.openSampleInFourierEngine(activeSampleData, activeTitle + ".wav");
            }
        });

        previewStatsLabel.setStyle("-fx-font-size: 11px; -fx-text-fill: #57606a;");
        HBox previewActions = new HBox(8,
                playPreviewBtn, stopPreviewBtn, new Separator(),
                saveE3AudioBtn, sendToRecorderBtn, sendToSamplerBtn, sendToFourierBtn,
                new Separator(), previewStatsLabel
        );
        previewActions.setAlignment(Pos.CENTER_LEFT);

        // --- Inner Tabs for Generation / Analysis / Live ---
        TabPane modeTabs = new TabPane();
        modeTabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);

        Tab generateTab = new Tab("Generate AI Audio (TTS)", buildGenerationPane());
        Tab analyzeTab = new Tab("Analyze Audio (.e3audio / .wav)", buildAnalysisPane());
        Tab liveTab = new Tab("Gemini Live (Real-Time Voice)", buildLivePane());
        modeTabs.getTabs().addAll(generateTab, analyzeTab, liveTab);

        root.getChildren().addAll(
                apiBar,
                statusBar,
                modeTabs,
                waveformCanvas,
                previewActions
        );

        setContent(root);
        setFitToWidth(true);
    }

    private VBox buildGenerationPane() {
        ttsModelCombo.setItems(FXCollections.observableArrayList(GeminiAudioHelper.TTS_MODELS));
        ttsModelCombo.setEditable(true);
        ttsModelCombo.getSelectionModel().select(0);
        ttsModelCombo.setPrefWidth(220);

        ttsVoiceCombo.setItems(FXCollections.observableArrayList(GeminiAudioHelper.STUDIO_VOICES));
        ttsVoiceCombo.getSelectionModel().select("Kore");
        ttsVoiceCombo.setPrefWidth(130);

        List<AudioRecorderPanel.MidiNoteItem> midiItems = new ArrayList<>(128);
        for (int m = 0; m <= 127; m++) {
            midiItems.add(new AudioRecorderPanel.MidiNoteItem(m, m + " — " + SoundProductionSystem.midiToNoteName(m)));
        }
        rootNoteCombo.setItems(FXCollections.observableArrayList(midiItems));
        rootNoteCombo.getSelectionModel().select(60);
        rootNoteCombo.setPrefWidth(160);

        styleField.setPromptText("Optional style (e.g. warm, rhythmic, whispered, energetic)");
        styleField.setPrefWidth(260);

        HBox row1 = new HBox(8,
                new Label("Model :"), ttsModelCombo,
                new Label("Voice :"), ttsVoiceCombo,
                new Label("Root MIDI :"), rootNoteCombo
        );
        row1.setAlignment(Pos.CENTER_LEFT);

        ttsPromptArea.setPromptText("Enter text or vocal phrase for Gemini to synthesize as playable audio...");
        ttsPromptArea.setPrefRowCount(3);
        ttsPromptArea.setWrapText(true);

        generateBtn.setStyle("-fx-background-color: #0969da; -fx-text-fill: white; -fx-font-weight: bold; -fx-padding: 6 14;");
        generateBtn.setOnAction(e -> runAudioGeneration());

        HBox row2 = new HBox(8, new Label("Style :"), styleField, generateBtn);
        row2.setAlignment(Pos.CENTER_LEFT);

        VBox box = new VBox(8, row1, ttsPromptArea, row2);
        box.setPadding(new Insets(10));
        return box;
    }

    private VBox buildAnalysisPane() {
        analysisModelCombo.setItems(FXCollections.observableArrayList(GeminiAudioHelper.ANALYSIS_MODELS));
        analysisModelCombo.setEditable(true);
        analysisModelCombo.getSelectionModel().select(0);
        analysisModelCombo.setPrefWidth(200);

        srcRecorderRb.setToggleGroup(analysisSourceGroup);
        srcAiGeneratedRb.setToggleGroup(analysisSourceGroup);
        srcFileRb.setToggleGroup(analysisSourceGroup);
        srcRecorderRb.setSelected(true);

        chooseFileBtn.setOnAction(e -> chooseAnalysisFile());

        HBox srcRow = new HBox(10,
                new Label("Model :"), analysisModelCombo,
                new Separator(),
                new Label("Input :"), srcRecorderRb, srcAiGeneratedRb, srcFileRb, chooseFileBtn
        );
        srcRow.setAlignment(Pos.CENTER_LEFT);

        analysisQuestionField.setPromptText("Optional focus question (e.g. Identify the chord, key, rhythm, or vocal timbre)");
        HBox.setHgrow(analysisQuestionField, Priority.ALWAYS);

        analyzeBtn.setStyle("-fx-background-color: #8250df; -fx-text-fill: white; -fx-font-weight: bold;");
        analyzeBtn.setOnAction(e -> runAudioAnalysis());

        applyToRecorderBtn.setDisable(true);
        applyToRecorderBtn.setOnAction(e -> {
            if (app != null && lastAnalysisResult != null) {
                app.applyGeminiAnalysisToRecorder(lastAnalysisResult);
                statusLabel.setText("Applied root MIDI (" + lastAnalysisResult.getEstimatedRootMidi()
                        + ") & " + lastAnalysisResult.getSuggestedMarkers().size() + " markers to Recorder.");
            }
        });

        HBox qRow = new HBox(8, new Label("Prompt :"), analysisQuestionField, analyzeBtn, applyToRecorderBtn);
        qRow.setAlignment(Pos.CENTER_LEFT);

        analysisOutputArea.setEditable(false);
        analysisOutputArea.setPrefRowCount(6);
        analysisOutputArea.setWrapText(true);
        analysisOutputArea.setPromptText("Gemini audio analysis results (summary, timbre, root MIDI, suggested cue markers) will appear here...");

        VBox box = new VBox(8, srcRow, qRow, analysisOutputArea);
        box.setPadding(new Insets(10));
        return box;
    }

    private VBox buildLivePane() {
        liveModelCombo.setItems(FXCollections.observableArrayList(GeminiAudioHelper.LIVE_MODELS));
        liveModelCombo.setEditable(true);
        liveModelCombo.getSelectionModel().select(0);
        liveModelCombo.setPrefWidth(270);

        liveVoiceCombo.setItems(FXCollections.observableArrayList(GeminiAudioHelper.STUDIO_VOICES));
        liveVoiceCombo.getSelectionModel().select("Puck");
        liveVoiceCombo.setPrefWidth(120);

        liveToggleBtn.setStyle("-fx-background-color: #1f883d; -fx-text-fill: white; -fx-font-weight: bold;");
        liveToggleBtn.setOnAction(e -> toggleLiveSession());

        liveCaptureBtn.setDisable(true);
        liveCaptureBtn.setOnAction(e -> captureLiveResponseAsSample());

        HBox top = new HBox(8,
                new Label("Live Model :"), liveModelCombo,
                new Label("Voice :"), liveVoiceCombo,
                liveToggleBtn, liveCaptureBtn
        );
        top.setAlignment(Pos.CENTER_LEFT);

        liveSystemField.setPromptText("System instruction for Gemini Live");
        HBox.setHgrow(liveSystemField, Priority.ALWAYS);
        HBox sysRow = new HBox(8, new Label("System :"), liveSystemField);
        sysRow.setAlignment(Pos.CENTER_LEFT);

        liveTextTurnField.setPromptText("Send a text message during an active Live session...");
        HBox.setHgrow(liveTextTurnField, Priority.ALWAYS);
        liveSendTextBtn.setDisable(true);
        liveSendTextBtn.setOnAction(e -> {
            if (liveSession != null && liveSession.isConnected() && !liveTextTurnField.getText().isBlank()) {
                String txt = liveTextTurnField.getText().trim();
                liveLogArea.appendText("You: " + txt + "\n");
                liveSession.sendTextTurn(txt);
                liveTextTurnField.clear();
            }
        });
        HBox textRow = new HBox(8, liveTextTurnField, liveSendTextBtn);
        textRow.setAlignment(Pos.CENTER_LEFT);

        liveLogArea.setEditable(false);
        liveLogArea.setPrefRowCount(5);
        liveLogArea.setWrapText(true);

        VBox box = new VBox(8, top, sysRow, textRow, liveLogArea);
        box.setPadding(new Insets(10));
        return box;
    }

    private void refreshEnvKeyStatus() {
        String explicit = apiKeyField.getText() != null ? apiKeyField.getText().trim() : "";
        if (!explicit.isEmpty()) {
            apiKeyStatusLabel.setText("Key: UI input");
            apiKeyStatusLabel.setStyle("-fx-text-fill: #1a7f37; -fx-font-size: 11px;");
        } else if (!GeminiAudioHelper.resolveApiKey("").isEmpty()) {
            apiKeyStatusLabel.setText("Key: Env var detected");
            apiKeyStatusLabel.setStyle("-fx-text-fill: #1a7f37; -fx-font-size: 11px;");
        } else {
            apiKeyStatusLabel.setText("Key: Missing");
            apiKeyStatusLabel.setStyle("-fx-text-fill: #cf222e; -fx-font-size: 11px;");
        }
    }

    public String getEffectiveApiKey() {
        return GeminiAudioHelper.resolveApiKey(apiKeyField.getText());
    }

    private void runAudioGeneration() {
        String key = getEffectiveApiKey();
        if (key.isEmpty()) {
            statusLabel.setText("Erreur : clé API Gemini manquante (champ ou GEMINI_API_KEY).");
            return;
        }
        String prompt = ttsPromptArea.getText() != null ? ttsPromptArea.getText().trim() : "";
        if (prompt.isEmpty()) {
            statusLabel.setText("Entrez un prompt texte à synthétiser.");
            return;
        }

        String model = ttsModelCombo.getEditor().getText();
        if (model == null || model.isBlank()) model = ttsModelCombo.getValue();
        String voice = ttsVoiceCombo.getValue() != null ? ttsVoiceCombo.getValue() : "Kore";
        String style = styleField.getText();
        int rootMidi = rootNoteCombo.getValue() != null ? rootNoteCombo.getValue().getMidi() : 60;

        final String fModel = model;
        generateBtn.setDisable(true);
        progressIndicator.setVisible(true);
        statusLabel.setText("Génération audio Gemini en cours (" + fModel + " / " + voice + ")...");

        Task<GeminiAudioGenerationResult> task = new Task<>() {
            @Override
            protected GeminiAudioGenerationResult call() {
                return GeminiAudioClient.generateSpeechOrAudio(
                        key, fModel, prompt, voice, style, 44100, 2, rootMidi
                );
            }
        };

        task.setOnSucceeded(e -> {
            generateBtn.setDisable(false);
            progressIndicator.setVisible(false);
            GeminiAudioGenerationResult res = task.getValue();
            setActiveSample(res.getSampleData(), "Gemini-" + res.getVoiceName());
            statusLabel.setText("Audio Gemini généré (" + res.getRawMimeType() + " -> 44100 Hz stereo).");
        });

        task.setOnFailed(e -> {
            generateBtn.setDisable(false);
            progressIndicator.setVisible(false);
            Throwable ex = task.getException();
            statusLabel.setText("Erreur Gemini TTS : " + (ex != null ? ex.getMessage() : "inconnue"));
            if (ex != null) ex.printStackTrace();
        });

        Thread t = new Thread(task, "Gemini-TTS-Worker");
        t.setDaemon(true);
        t.start();
    }

    public void setAnalysisInputSample(SampleData sample, String label) {
        this.externalFileSample = sample;
        this.externalFileName = label;
        this.srcFileRb.setSelected(true);
        if (sample != null) {
            setActiveSample(sample, label != null ? label : "RecorderTake");
        }
    }

    private void chooseAnalysisFile() {
        FileChooser fc = new FileChooser();
        fc.setTitle("Choose .e3audio or .wav file");
        fc.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("Audio Files (*.e3audio, *.wav)", "*.e3audio", "*.wav", "*.WAV")
        );
        File chosen = fc.showOpenDialog(getScene() != null ? getScene().getWindow() : null);
        if (chosen == null) return;
        try {
            if (chosen.getName().toLowerCase(Locale.ROOT).endsWith(".e3audio")) {
                E3AudioData data = E3AudioLoader.load(chosen);
                externalFileSample = data.getSampleData();
                externalFileName = data.getManifest().getTitle();
            } else {
                try (FileInputStream fis = new FileInputStream(chosen)) {
                    externalFileSample = WavReader.read(fis, 60);
                    externalFileName = chosen.getName();
                }
            }
            srcFileRb.setSelected(true);
            setActiveSample(externalFileSample, externalFileName);
            statusLabel.setText("Fichier chargé pour analyse : " + chosen.getName());
        } catch (Exception ex) {
            statusLabel.setText("Erreur lecture fichier : " + ex.getMessage());
        }
    }

    private void runAudioAnalysis() {
        String key = getEffectiveApiKey();
        if (key.isEmpty()) {
            statusLabel.setText("Erreur : clé API Gemini manquante (champ ou GEMINI_API_KEY).");
            return;
        }

        SampleData target = null;
        if (srcRecorderRb.isSelected() && app != null && app.getAudioRecorderPanel() != null) {
            target = app.getAudioRecorderPanel().getCurrentSampleData();
        } else if (srcAiGeneratedRb.isSelected()) {
            target = activeSampleData;
        } else if (srcFileRb.isSelected()) {
            target = externalFileSample;
        }

        if (target == null || target.getFrameCount() == 0) {
            statusLabel.setText("Aucun audio disponible pour l'analyse (enregistrez ou chargez un fichier).");
            return;
        }

        String model = analysisModelCombo.getEditor().getText();
        if (model == null || model.isBlank()) model = analysisModelCombo.getValue();
        final String fModel = model;
        final SampleData fTarget = target;
        final String question = analysisQuestionField.getText() != null ? analysisQuestionField.getText() : "";

        analyzeBtn.setDisable(true);
        progressIndicator.setVisible(true);
        statusLabel.setText("Analyse audio Gemini en cours (" + fModel + ")...");

        Task<GeminiAudioAnalysisResult> task = new Task<>() {
            @Override
            protected GeminiAudioAnalysisResult call() {
                return GeminiAudioClient.analyzeAudio(key, fModel, fTarget, question);
            }
        };

        task.setOnSucceeded(e -> {
            analyzeBtn.setDisable(false);
            progressIndicator.setVisible(false);
            GeminiAudioAnalysisResult res = task.getValue();
            lastAnalysisResult = res;
            applyToRecorderBtn.setDisable(false);

            StringBuilder sb = new StringBuilder();
            sb.append("Summary: ").append(res.getSummary()).append('\n');
            sb.append("Instrument: ").append(res.getDetectedInstrument()).append('\n');
            sb.append("Timbre: ").append(res.getTimbreDescription()).append('\n');
            sb.append("Estimated Root Note: ").append(res.getEstimatedNoteName())
                    .append(" (MIDI ").append(res.getEstimatedRootMidi()).append(")\n");
            sb.append("Suggested Title: ").append(res.getSuggestedTitle()).append('\n');
            sb.append(String.format(Locale.US, "Suggested Fourier Tilt: %+.1f dB/oct | Formant Shift: %.2fx\n",
                    res.getSuggestedSpectralTiltDb(), res.getSuggestedFormantShift()));
            if (!res.getSuggestedMarkers().isEmpty()) {
                sb.append("Suggested Markers:\n");
                res.getSuggestedMarkers().forEach(m ->
                        sb.append(String.format(Locale.US, "  - %s @ %.2f s\n", m.getLabel(), m.getTimeSeconds())));
            }
            analysisOutputArea.setText(sb.toString());
            statusLabel.setText("Analyse Gemini terminée.");
        });

        task.setOnFailed(e -> {
            analyzeBtn.setDisable(false);
            progressIndicator.setVisible(false);
            Throwable ex = task.getException();
            statusLabel.setText("Erreur analyse Gemini : " + (ex != null ? ex.getMessage() : "inconnue"));
            if (ex != null) ex.printStackTrace();
        });

        Thread t = new Thread(task, "Gemini-Analyze-Worker");
        t.setDaemon(true);
        t.start();
    }

    private void toggleLiveSession() {
        if (liveSession != null && liveSession.isConnected()) {
            stopLiveSession();
            return;
        }
        String key = getEffectiveApiKey();
        if (key.isEmpty()) {
            statusLabel.setText("Erreur : clé API Gemini manquante pour Live API.");
            return;
        }

        String model = liveModelCombo.getEditor().getText();
        if (model == null || model.isBlank()) model = liveModelCombo.getValue();
        String voice = liveVoiceCombo.getValue() != null ? liveVoiceCombo.getValue() : "Puck";
        String sys = liveSystemField.getText() != null ? liveSystemField.getText() : "";

        liveLogArea.appendText("Connecting to Gemini Live (" + model + ")...\n");
        liveToggleBtn.setText("Connecting...");
        liveToggleBtn.setDisable(true);

        liveSession = new GeminiLiveSession(new GeminiLiveSession.Listener() {
            @Override
            public void onConnected() {
                Platform.runLater(() -> {
                    liveToggleBtn.setDisable(false);
                    liveToggleBtn.setText("■ Stop Live Session");
                    liveToggleBtn.setStyle("-fx-background-color: #cf222e; -fx-text-fill: white; -fx-font-weight: bold;");
                    liveSendTextBtn.setDisable(false);
                    liveCaptureBtn.setDisable(false);
                    liveLogArea.appendText("Connected! Speak into your microphone or send a text turn.\n");
                    statusLabel.setText("Gemini Live connecté.");
                });
                startLiveMicStreaming();
            }

            @Override
            public void onTextMessage(String text) {
                Platform.runLater(() -> liveLogArea.appendText("Gemini: " + text + "\n"));
            }

            @Override
            public void onAudioChunkReceived(byte[] pcm24kMono) {
                // Live playback handled inside GeminiLiveSession
            }

            @Override
            public void onTurnComplete() {
                Platform.runLater(() -> liveLogArea.appendText("--- turn complete ---\n"));
            }

            @Override
            public void onError(String errorMessage) {
                Platform.runLater(() -> {
                    liveLogArea.appendText("Error: " + errorMessage + "\n");
                    statusLabel.setText("Gemini Live erreur : " + errorMessage);
                    resetLiveUi();
                });
            }

            @Override
            public void onClosed(String reason) {
                Platform.runLater(() -> {
                    liveLogArea.appendText(reason + "\n");
                    resetLiveUi();
                });
            }
        });

        liveSession.connect(key, model, voice, sys);
    }

    private void startLiveMicStreaming() {
        if (liveMicStreaming.get()) return;
        liveMicStreaming.set(true);
        liveMicThread = new Thread(() -> {
            AudioFormat fmt = new AudioFormat(16000f, 16, 1, true, false);
            try {
                TargetDataLine line = AudioSystem.getTargetDataLine(fmt);
                line.open(fmt, 3200);
                line.start();
                liveMicLine = line;

                byte[] buf = new byte[1600]; // 50ms of 16kHz 16-bit mono
                while (liveMicStreaming.get() && liveSession != null && liveSession.isConnected()) {
                    int n = line.read(buf, 0, buf.length);
                    if (n > 0) {
                        liveSession.sendMicPcm16kChunk(buf, n);
                    }
                }
            } catch (Exception ex) {
                Platform.runLater(() -> liveLogArea.appendText("Mic stream warning (text turns still work): " + ex.getMessage() + "\n"));
            } finally {
                if (liveMicLine != null) {
                    try {
                        liveMicLine.stop();
                        liveMicLine.close();
                    } catch (Exception ignored) {
                    }
                    liveMicLine = null;
                }
            }
        }, "Gemini-Live-Mic");
        liveMicThread.setDaemon(true);
        liveMicThread.start();
    }

    private void stopLiveSession() {
        liveMicStreaming.set(false);
        if (liveMicLine != null) {
            try {
                liveMicLine.stop();
                liveMicLine.close();
            } catch (Exception ignored) {
            }
            liveMicLine = null;
        }
        if (liveSession != null) {
            liveSession.close();
        }
        resetLiveUi();
    }

    private void resetLiveUi() {
        liveToggleBtn.setDisable(false);
        liveToggleBtn.setText("Start Live Voice Session");
        liveToggleBtn.setStyle("-fx-background-color: #1f883d; -fx-text-fill: white; -fx-font-weight: bold;");
        liveSendTextBtn.setDisable(true);
    }

    private void captureLiveResponseAsSample() {
        if (liveSession == null) return;
        int rootMidi = rootNoteCombo.getValue() != null ? rootNoteCombo.getValue().getMidi() : 60;
        SampleData captured = liveSession.getCapturedSampleData(44100, 2, rootMidi);
        if (captured == null || captured.getFrameCount() == 0) {
            statusLabel.setText("Aucun audio Gemini Live capturé pour l'instant.");
            return;
        }
        setActiveSample(captured, "Gemini-Live-Capture");
        statusLabel.setText("Audio Gemini Live capturé (" + String.format(Locale.US, "%.2f s",
                captured.getFrameCount() / (double) captured.getSampleRate()) + ").");
    }

    private void setActiveSample(SampleData sample, String title) {
        this.activeSampleData = sample;
        this.activeTitle = title != null && !title.isBlank() ? title : "Gemini-AI-Audio";
        boolean enabled = sample != null && sample.getFrameCount() > 0;
        playPreviewBtn.setDisable(!enabled);
        saveE3AudioBtn.setDisable(!enabled);
        sendToRecorderBtn.setDisable(!enabled);
        sendToSamplerBtn.setDisable(!enabled);
        sendToFourierBtn.setDisable(!enabled);

        if (enabled) {
            AudioRecorderUtils.AudioStats stats = AudioRecorderUtils.computeStats(sample);
            previewStatsLabel.setText(String.format(Locale.US,
                    "%d Hz | %d ch | %.2f s | Peak %.2f | RMS %.1f dB",
                    sample.getSampleRate(), sample.getChannels(),
                    sample.getFrameCount() / (double) sample.getSampleRate(),
                    stats.peak, stats.rmsDb));
        } else {
            previewStatsLabel.setText("No AI audio loaded");
        }
        SamplerWizardDialog.drawWaveform(waveformCanvas, sample, null, this.activeTitle);
    }

    private void saveActiveAsE3Audio() {
        if (activeSampleData == null || activeSampleData.getFrameCount() == 0) return;
        FileChooser fc = new FileChooser();
        fc.setTitle("Save AI Audio as .e3audio");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Empty3 Audio (*.e3audio)", "*.e3audio"));
        File recDir = new File("recordings");
        fc.setInitialDirectory((recDir.isDirectory() ? recDir : new File(".")).getAbsoluteFile());
        fc.setInitialFileName(AudioRecorderUtils.sanitizeFileName(activeTitle) + ".e3audio");

        File chosen = fc.showSaveDialog(getScene() != null ? getScene().getWindow() : null);
        if (chosen == null) return;
        if (!chosen.getName().toLowerCase(Locale.ROOT).endsWith(".e3audio")) {
            chosen = new File(chosen.getParentFile(), chosen.getName() + ".e3audio");
        }
        try {
            E3AudioWriter.write(chosen, activeTitle, activeSampleData, "Gemini AI", "GEMINI_AI");
            statusLabel.setText("Sauvegardé .e3audio : " + chosen.getName());
        } catch (Exception ex) {
            statusLabel.setText("Erreur sauvegarde .e3audio : " + ex.getMessage());
        }
    }

    private void startPreviewPlayback() {
        if (activeSampleData == null || activeSampleData.getFrameCount() == 0 || playingPreview.get()) return;
        final SampleData sample = activeSampleData;
        playingPreview.set(true);
        playPreviewBtn.setDisable(true);
        stopPreviewBtn.setDisable(false);

        previewThread = new Thread(() -> {
            AudioFormat fmt = new AudioFormat(sample.getSampleRate(), 16, sample.getChannels(), true, false);
            SourceDataLine line = null;
            try {
                line = AudioSystem.getSourceDataLine(fmt);
                line.open(fmt, 8192);
                line.start();
                previewLine = line;

                int chCount = sample.getChannels();
                int total = sample.getFrameCount();
                int block = 1024;
                byte[] pcm = new byte[block * chCount * 2];
                for (int start = 0; start < total && playingPreview.get(); start += block) {
                    int count = Math.min(block, total - start);
                    for (int f = 0; f < count; f++) {
                        for (int ch = 0; ch < chCount; ch++) {
                            float val = Math.max(-1f, Math.min(1f, sample.getSample(start + f, ch)));
                            short s = (short) (val * 32767f);
                            int idx = (f * chCount + ch) * 2;
                            pcm[idx] = (byte) (s & 0xff);
                            pcm[idx + 1] = (byte) ((s >> 8) & 0xff);
                        }
                    }
                    line.write(pcm, 0, count * chCount * 2);
                }
                if (playingPreview.get() && line.isOpen()) {
                    line.drain();
                }
            } catch (Exception ex) {
                Platform.runLater(() -> statusLabel.setText("Erreur lecture preview : " + ex.getMessage()));
            } finally {
                if (line != null) {
                    try {
                        line.stop();
                        line.close();
                    } catch (Exception ignored) {
                    }
                }
                previewLine = null;
                playingPreview.set(false);
                Platform.runLater(() -> {
                    playPreviewBtn.setDisable(activeSampleData == null);
                    stopPreviewBtn.setDisable(true);
                });
            }
        }, "Gemini-AI-Preview");
        previewThread.setDaemon(true);
        previewThread.start();
    }

    private void stopPreviewPlayback() {
        playingPreview.set(false);
        if (previewLine != null) {
            try {
                previewLine.stop();
                previewLine.close();
            } catch (Exception ignored) {
            }
            previewLine = null;
        }
        playPreviewBtn.setDisable(activeSampleData == null);
        stopPreviewBtn.setDisable(true);
    }

    public void close() {
        stopPreviewPlayback();
        stopLiveSession();
    }
}

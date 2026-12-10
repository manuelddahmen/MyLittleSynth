package one.empty3.apps.mylittlesynth;

import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;
import one.empty3.audio.sampler.ai.GeminiAudioAnalysisResult;
import one.empty3.audio.sampler.ai.GeminiAudioClient;
import one.empty3.audio.sampler.ai.GeminiAudioGenerationResult;
import one.empty3.audio.sampler.ai.GeminiAudioHelper;
import one.empty3.audio.sampler.core.LoopRegion;
import one.empty3.audio.sampler.core.SampleData;
import one.empty3.audio.sampler.core.WavWriter;
import one.empty3.audio.sampler.dsp.analyzer.SignalAnalyzer;
import one.empty3.audio.sampler.dsp.model.SinusoidalComponent;
import one.empty3.audio.sampler.dsp.model.SpectralModel;
import one.empty3.audio.sampler.dsp.model.SpectralModelFrame;
import one.empty3.audio.sampler.io.AdsrManifest;
import one.empty3.audio.sampler.io.AudioMarkerManifest;
import one.empty3.audio.sampler.io.E3AudioData;
import one.empty3.audio.sampler.io.E3AudioLoader;
import one.empty3.audio.sampler.io.E3AudioManifest;
import one.empty3.audio.sampler.io.E3AudioWriter;
import one.empty3.audio.sampler.io.LoopManifest;
import one.empty3.audio.sampler.io.SpectralSummaryManifest;

import javax.sound.sampled.*;
import java.io.File;
import java.io.FileOutputStream;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Onglet d'enregistrement audio complet pour MyLittleSynth :
 * - Capture Microphone, Sortie Synth/Sampler/MIDI, ou Mix (Micro + Synth)
 * - Contrôles complets : Record, Pause/Resume, Play/Stop, Gain, Périphérique, Format, Monitoring
 * - Marqueurs temporels, métadonnées, analyse spectrale FFT, VU-mètre stéréo en temps réel
 * - Enregistrement et chargement natif au format .e3audio (archive ZIP audio.json + WAV)
 * - Export WAV et envoi direct vers le Sampler WAV ou le Fourier Engine
 */
public class AudioRecorderPanel extends ScrollPane {

    public enum CaptureSource {
        MICROPHONE("MICROPHONE", "Microphone"),
        SYNTH_OUTPUT("SYNTH_OUTPUT", "Synth / Sampler Output"),
        MIX("MIX", "Mix (Mic + Synth)");

        private final String id;
        private final String label;

        CaptureSource(String id, String label) {
            this.id = id;
            this.label = label;
        }

        public String getId() {
            return id;
        }

        public String getLabel() {
            return label;
        }
    }

    public static class MixerDeviceItem {
        private final Mixer.Info mixerInfo;
        private final String label;

        public MixerDeviceItem(Mixer.Info mixerInfo, String label) {
            this.mixerInfo = mixerInfo;
            this.label = label;
        }

        public Mixer.Info getMixerInfo() {
            return mixerInfo;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public static class MidiNoteItem {
        private final int midi;
        private final String label;

        public MidiNoteItem(int midi, String label) {
            this.midi = midi;
            this.label = label;
        }

        public int getMidi() {
            return midi;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private static final DateTimeFormatter TITLE_TIME_FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US);

    private final App app;

    // --- Transport Controls ---
    private final Button recordBtn = new Button("● Record");
    private final Button pauseBtn = new Button("⏸ Pause");
    private final Button playBtn = new Button("▶ Play");
    private final Button stopPlayBtn = new Button("■ Stop");
    private final Button clearBtn = new Button("Clear");
    private final Button saveE3AudioBtn = new Button("Save .e3audio...");
    private final Button openE3AudioBtn = new Button("Open .e3audio...");
    private final Button exportWavBtn = new Button("Export .wav...");
    private final Label timerLabel = new Label("00:00.00");
    private final Label statusLabel = new Label("Prêt — Choisissez une source et cliquez sur Record (.e3audio)");

    // --- Capture & Format Controls ---
    private final ToggleGroup sourceGroup = new ToggleGroup();
    private final RadioButton micSourceRb = new RadioButton("Microphone");
    private final RadioButton synthSourceRb = new RadioButton("Synth / Sampler Output");
    private final RadioButton mixSourceRb = new RadioButton("Mix (Mic + Synth)");

    private final ComboBox<MixerDeviceItem> deviceCombo = new ComboBox<>();
    private final Button refreshDevicesBtn = new Button("↻");
    private final ComboBox<Integer> sampleRateCombo = new ComboBox<>();
    private final ComboBox<String> channelsCombo = new ComboBox<>();
    private final Slider gainSlider = new Slider(0.0, 200.0, 100.0);
    private final Label gainValLabel = new Label("100% (0.0 dB)");
    private final CheckBox monitorMicCheck = new CheckBox("Monitor Mic");
    private final CheckBox autoSaveCheck = new CheckBox("Auto-save .e3audio on Stop");
    private final CheckBox analyzeSpectralCheck = new CheckBox("Analyze FFT on Stop");
    private final CheckBox showSpectrumCheck = new CheckBox("Show FFT Spectrum");

    // --- Metadata & Markers ---
    private final TextField titleField = new TextField();
    private final TextField authorField = new TextField("Empty3");
    private final ComboBox<MidiNoteItem> rootNoteCombo = new ComboBox<>();
    private final TextField markerLabelField = new TextField();
    private final Button addMarkerBtn = new Button("+ Marker");
    private final Button clearMarkersBtn = new Button("Clear Markers");
    private final Label markersInfoLabel = new Label("Markers: 0");
    private final Label audioStatsLabel = new Label("No recording loaded");

    // --- Integration ---
    private final Button sendToSamplerBtn = new Button("Send to WAV Sampler");
    private final Button sendToFourierBtn = new Button("Send to Fourier Engine");
    private final Button analyzeGeminiBtn = new Button("Open in AI Audio Tab...");

    // --- Inline Gemini AI Audio (Option A) ---
    private final PasswordField geminiApiKeyField = new PasswordField();
    private final ComboBox<String> geminiVoiceCombo = new ComboBox<>();
    private final TextField geminiPromptField = new TextField();
    private final Button geminiGenerateBtn = new Button("Generate AI Audio -> Recorder");
    private final TextField geminiQuestionField = new TextField();
    private final Button geminiInlineAnalyzeBtn = new Button("Analyze Take (AI)");
    private final Button geminiApplyAnalysisBtn = new Button("Apply Root & Markers");
    private final TextArea geminiInlineResultArea = new TextArea();
    private GeminiAudioAnalysisResult lastInlineAnalysisResult;

    // --- Visuals ---
    private final Canvas meterCanvas = new Canvas(680, 36);
    private final Canvas waveformCanvas = new Canvas(680, 210);
    private final Slider playbackSeekSlider = new Slider(0.0, 1.0, 0.0);

    // --- Recording & Playback State ---
    private final Object bufferLock = new Object();
    private final List<float[]> recordedChunks = new ArrayList<>();
    private int totalRecordedFrames = 0;
    private int activeSampleRate = 44100;
    private int activeChannels = 2;
    private CaptureSource activeCaptureSource = CaptureSource.MIX;

    private final AtomicBoolean recording = new AtomicBoolean(false);
    private final AtomicBoolean paused = new AtomicBoolean(false);
    private final AtomicBoolean playingBack = new AtomicBoolean(false);
    private final AtomicInteger playbackFrameIndex = new AtomicInteger(0);

    private volatile long accumulatedActiveNanos = 0L;
    private volatile long segmentStartNanos = 0L;
    private volatile float livePeakL = 0f;
    private volatile float livePeakR = 0f;
    private volatile float liveRmsL = 0f;
    private volatile float liveRmsR = 0f;

    private Thread captureThread;
    private Thread playbackThread;
    private TargetDataLine activeMicLine;
    private SourceDataLine activeMonitorLine;
    private SourceDataLine activePlaybackLine;

    private final ConcurrentLinkedQueue<float[]> synthTapQueue = new ConcurrentLinkedQueue<>();
    private SoundProductionSystem.PcmTapListener spsTapListener;

    private SampleData currentSampleData;
    private E3AudioManifest currentManifest;
    private SpectralModel currentSpectralModel;
    private SpectralSummaryManifest currentSpectralSummary;
    private File lastSavedE3AudioFile;
    private final List<AudioMarkerManifest> markers = Collections.synchronizedList(new ArrayList<>());

    private AnimationTimer uiRefreshTimer;
    private long lastRedrawNanos = 0L;

    public AudioRecorderPanel(App app) {
        this.app = app;
        initUI();
        refreshInputDevices();
        startUiRefreshTimer();
    }

    private void initUI() {
        VBox root = new VBox(10);
        root.setPadding(new Insets(12));
        root.setFillWidth(true);

        // --- 1. Transport Bar ---
        recordBtn.setStyle(getRecordIdleStyle());
        recordBtn.setMinWidth(130);
        recordBtn.setOnAction(e -> toggleRecording());

        pauseBtn.setDisable(true);
        pauseBtn.setOnAction(e -> togglePause());

        playBtn.setDisable(true);
        playBtn.setOnAction(e -> startPlayback());

        stopPlayBtn.setDisable(true);
        stopPlayBtn.setOnAction(e -> stopPlayback());

        clearBtn.setOnAction(e -> clearRecording());

        saveE3AudioBtn.setStyle("-fx-background-color: #1f883d; -fx-text-fill: white; -fx-font-weight: bold;");
        saveE3AudioBtn.setDisable(true);
        saveE3AudioBtn.setOnAction(e -> saveE3AudioAsDialog());

        openE3AudioBtn.setOnAction(e -> openE3AudioDialog());

        exportWavBtn.setDisable(true);
        exportWavBtn.setOnAction(e -> exportWavDialog());

        timerLabel.setStyle("-fx-font-family: 'Consolas', 'Monospaced', monospace; -fx-font-size: 18px; -fx-font-weight: bold; -fx-text-fill: #1f2328; -fx-padding: 2 8; -fx-background-color: #eaeef2; -fx-background-radius: 4;");

        HBox transportRow = new HBox(8,
                recordBtn, pauseBtn, playBtn, stopPlayBtn, clearBtn,
                new Separator(),
                saveE3AudioBtn, openE3AudioBtn, exportWavBtn,
                new Separator(),
                timerLabel
        );
        transportRow.setAlignment(Pos.CENTER_LEFT);

        statusLabel.setStyle("-fx-font-size: 12px; -fx-text-fill: #24292f;");
        statusLabel.setWrapText(true);

        // --- 2. Source, Device & Format Controls ---
        micSourceRb.setToggleGroup(sourceGroup);
        synthSourceRb.setToggleGroup(sourceGroup);
        mixSourceRb.setToggleGroup(sourceGroup);
        mixSourceRb.setSelected(true);
        micSourceRb.setUserData(CaptureSource.MICROPHONE);
        synthSourceRb.setUserData(CaptureSource.SYNTH_OUTPUT);
        mixSourceRb.setUserData(CaptureSource.MIX);

        sourceGroup.selectedToggleProperty().addListener((obs, o, n) -> updateSourceControlAvailability());

        HBox sourceRow = new HBox(12,
                new Label("Source :"),
                micSourceRb, synthSourceRb, mixSourceRb
        );
        sourceRow.setAlignment(Pos.CENTER_LEFT);

        deviceCombo.setPrefWidth(260);
        refreshDevicesBtn.setTooltip(new Tooltip("Refresh audio input devices"));
        refreshDevicesBtn.setOnAction(e -> refreshInputDevices());

        sampleRateCombo.setItems(FXCollections.observableArrayList(44100, 48000, 22050));
        sampleRateCombo.getSelectionModel().select(Integer.valueOf(44100));

        channelsCombo.setItems(FXCollections.observableArrayList("Stereo (2 ch)", "Mono (1 ch)"));
        channelsCombo.getSelectionModel().select(0);

        gainSlider.setPrefWidth(150);
        gainSlider.valueProperty().addListener((obs, ov, nv) -> updateGainLabel(nv.doubleValue()));
        updateGainLabel(gainSlider.getValue());

        HBox deviceRow = new HBox(8,
                new Label("Input Device :"), deviceCombo, refreshDevicesBtn,
                new Label("Rate :"), sampleRateCombo,
                new Label("Channels :"), channelsCombo,
                new Label("Gain :"), gainSlider, gainValLabel
        );
        deviceRow.setAlignment(Pos.CENTER_LEFT);

        autoSaveCheck.setSelected(true);
        analyzeSpectralCheck.setSelected(true);
        monitorMicCheck.setSelected(false);
        showSpectrumCheck.setSelected(false);
        showSpectrumCheck.setOnAction(e -> redrawWaveformCanvas());

        HBox optionsRow = new HBox(14,
                autoSaveCheck, analyzeSpectralCheck, monitorMicCheck, showSpectrumCheck
        );
        optionsRow.setAlignment(Pos.CENTER_LEFT);

        // --- 3. Metadata & Markers ---
        titleField.setText(generateDefaultTitle());
        titleField.setPrefWidth(190);
        authorField.setPrefWidth(110);

        List<MidiNoteItem> midiItems = new ArrayList<>(128);
        for (int m = 0; m <= 127; m++) {
            midiItems.add(new MidiNoteItem(m, m + " — " + SoundProductionSystem.midiToNoteName(m)));
        }
        rootNoteCombo.setItems(FXCollections.observableArrayList(midiItems));
        rootNoteCombo.getSelectionModel().select(60);
        rootNoteCombo.setPrefWidth(170);

        markerLabelField.setPromptText("Marker label (optional)");
        markerLabelField.setPrefWidth(140);
        addMarkerBtn.setOnAction(e -> addMarkerAtCurrentPosition());
        clearMarkersBtn.setOnAction(e -> {
            markers.clear();
            updateMarkersLabel();
            redrawWaveformCanvas();
        });

        HBox metaRow = new HBox(8,
                new Label("Title :"), titleField,
                new Label("Author :"), authorField,
                new Label("Root Note :"), rootNoteCombo,
                new Separator(),
                markerLabelField, addMarkerBtn, clearMarkersBtn, markersInfoLabel
        );
        metaRow.setAlignment(Pos.CENTER_LEFT);

        // --- 4. Live VU Meter & Waveform / Spectrum ---
        drawLevelMeter(0f, 0f, 0f, 0f);
        redrawWaveformCanvas();

        waveformCanvas.setOnMouseClicked(e -> {
            if (!recording.get() && currentSampleData != null && currentSampleData.getFrameCount() > 0) {
                double ratio = Math.max(0.0, Math.min(1.0, e.getX() / waveformCanvas.getWidth()));
                int targetFrame = (int) Math.round(ratio * (currentSampleData.getFrameCount() - 1));
                playbackFrameIndex.set(targetFrame);
                playbackSeekSlider.setValue(ratio);
                redrawWaveformCanvas();
            }
        });

        playbackSeekSlider.setDisable(true);
        playbackSeekSlider.setOnMouseReleased(e -> {
            if (currentSampleData != null && currentSampleData.getFrameCount() > 0) {
                int targetFrame = (int) Math.round(playbackSeekSlider.getValue() * (currentSampleData.getFrameCount() - 1));
                playbackFrameIndex.set(targetFrame);
                redrawWaveformCanvas();
            }
        });

        // --- 5. Integration Row ---
        sendToSamplerBtn.setStyle("-fx-background-color: #0969da; -fx-text-fill: white; -fx-font-weight: bold;");
        sendToSamplerBtn.setDisable(true);
        sendToSamplerBtn.setOnAction(e -> sendCurrentSampleToSampler());

        sendToFourierBtn.setStyle("-fx-background-color: #8250df; -fx-text-fill: white; -fx-font-weight: bold;");
        sendToFourierBtn.setDisable(true);
        sendToFourierBtn.setOnAction(e -> sendCurrentSampleToFourier());

        analyzeGeminiBtn.setStyle("-fx-background-color: #1f883d; -fx-text-fill: white; -fx-font-weight: bold;");
        analyzeGeminiBtn.setDisable(true);
        analyzeGeminiBtn.setOnAction(e -> {
            if (app != null && currentSampleData != null) {
                String name = titleField.getText() != null && !titleField.getText().isBlank()
                        ? titleField.getText().trim()
                        : "RecordedTake";
                app.openAudioInGeminiAnalyzer(currentSampleData, name);
            }
        });

        audioStatsLabel.setStyle("-fx-font-size: 11px; -fx-text-fill: #57606a;");

        HBox integrationRow = new HBox(10,
                sendToSamplerBtn, sendToFourierBtn, analyzeGeminiBtn, new Separator(), audioStatsLabel
        );
        integrationRow.setAlignment(Pos.CENTER_LEFT);

        // --- 6. Inline Gemini AI Audio Section (Option A) ---
        geminiApiKeyField.setPromptText("API Key (optional if set in AI tab or GEMINI_API_KEY)");
        geminiApiKeyField.setPrefWidth(220);

        geminiVoiceCombo.setItems(FXCollections.observableArrayList(GeminiAudioHelper.STUDIO_VOICES));
        geminiVoiceCombo.getSelectionModel().select("Kore");
        geminiVoiceCombo.setPrefWidth(115);

        geminiPromptField.setPromptText("Prompt AI voice / sample to generate directly into Recorder...");
        HBox.setHgrow(geminiPromptField, Priority.ALWAYS);

        geminiGenerateBtn.setStyle("-fx-background-color: #0969da; -fx-text-fill: white; -fx-font-weight: bold;");
        geminiGenerateBtn.setOnAction(e -> generateGeminiAudioIntoRecorder());

        HBox geminiGenRow = new HBox(8,
                new Label("Key :"), geminiApiKeyField,
                new Label("Voice :"), geminiVoiceCombo,
                geminiPromptField, geminiGenerateBtn
        );
        geminiGenRow.setAlignment(Pos.CENTER_LEFT);

        geminiQuestionField.setPromptText("Optional analysis prompt (e.g. Detect chord, instrument, vocal timbre, markers)...");
        HBox.setHgrow(geminiQuestionField, Priority.ALWAYS);

        geminiInlineAnalyzeBtn.setStyle("-fx-background-color: #8250df; -fx-text-fill: white; -fx-font-weight: bold;");
        geminiInlineAnalyzeBtn.setDisable(true);
        geminiInlineAnalyzeBtn.setOnAction(e -> analyzeTakeInlineWithGemini());

        geminiApplyAnalysisBtn.setDisable(true);
        geminiApplyAnalysisBtn.setOnAction(e -> {
            if (lastInlineAnalysisResult != null) {
                applyGeminiAnalysis(lastInlineAnalysisResult);
            }
        });

        HBox geminiAnalyzeRow = new HBox(8,
                new Label("Analyze :"), geminiQuestionField, geminiInlineAnalyzeBtn, geminiApplyAnalysisBtn
        );
        geminiAnalyzeRow.setAlignment(Pos.CENTER_LEFT);

        geminiInlineResultArea.setEditable(false);
        geminiInlineResultArea.setPrefRowCount(3);
        geminiInlineResultArea.setWrapText(true);
        geminiInlineResultArea.setPromptText("Inline Gemini AI audio analysis (instrument, root MIDI, markers) will appear here...");

        VBox geminiBox = new VBox(8, geminiGenRow, geminiAnalyzeRow, geminiInlineResultArea);
        geminiBox.setPadding(new Insets(8));
        TitledPane geminiSectionPane = new TitledPane("Gemini AI Audio (Generate Sample & Analyze .e3audio)", geminiBox);
        geminiSectionPane.setExpanded(true);

        root.getChildren().addAll(
                transportRow,
                statusLabel,
                new Separator(),
                sourceRow,
                deviceRow,
                optionsRow,
                metaRow,
                meterCanvas,
                waveformCanvas,
                playbackSeekSlider,
                integrationRow,
                geminiSectionPane
        );

        setContent(root);
        setFitToWidth(true);
        updateSourceControlAvailability();
    }

    private void updateSourceControlAvailability() {
        CaptureSource src = getSelectedCaptureSource();
        boolean usesMic = (src == CaptureSource.MICROPHONE || src == CaptureSource.MIX);
        deviceCombo.setDisable(!usesMic || recording.get());
        refreshDevicesBtn.setDisable(!usesMic || recording.get());
        monitorMicCheck.setDisable(!usesMic);
        sampleRateCombo.setDisable(recording.get());
        channelsCombo.setDisable(recording.get());
        micSourceRb.setDisable(recording.get());
        synthSourceRb.setDisable(recording.get());
        mixSourceRb.setDisable(recording.get());
    }

    private void updateGainLabel(double percent) {
        double ratio = percent / 100.0;
        String dbText = ratio <= 1e-4
                ? "-∞ dB"
                : String.format(Locale.US, "%+.1f dB", 20.0 * Math.log10(ratio));
        gainValLabel.setText(String.format(Locale.US, "%.0f%% (%s)", percent, dbText));
    }

    public CaptureSource getSelectedCaptureSource() {
        Toggle selected = sourceGroup.getSelectedToggle();
        if (selected != null && selected.getUserData() instanceof CaptureSource cs) {
            return cs;
        }
        return CaptureSource.MICROPHONE;
    }

    public void setCaptureSource(CaptureSource source) {
        if (source == CaptureSource.MICROPHONE) {
            micSourceRb.setSelected(true);
        } else if (source == CaptureSource.SYNTH_OUTPUT) {
            synthSourceRb.setSelected(true);
        } else {
            mixSourceRb.setSelected(true);
        }
    }

    public boolean isRecording() {
        return recording.get();
    }

    /**
     * Démarre/arrête l'enregistrement .e3audio de la sortie Synth/Sampler depuis un autre onglet (ex: bouton Record .e3audio de l'Accordéon 1).
     */
    public void toggleSynthE3AudioRecording() {
        if (!recording.get()) {
            setCaptureSource(CaptureSource.SYNTH_OUTPUT);
            startRecording();
        } else {
            stopRecording();
        }
    }

    public void toggleRecording() {
        if (!recording.get()) {
            startRecording();
        } else {
            stopRecording();
        }
    }

    public void refreshInputDevices() {
        List<MixerDeviceItem> items = new ArrayList<>();
        items.add(new MixerDeviceItem(null, "System Default Microphone"));

        AudioFormat probeFormat = new AudioFormat(44100f, 16, 1, true, false);
        DataLine.Info probeInfo = new DataLine.Info(TargetDataLine.class, probeFormat);

        Mixer.Info[] mixers = AudioSystem.getMixerInfo();
        for (Mixer.Info info : mixers) {
            try {
                Mixer mixer = AudioSystem.getMixer(info);
                if (mixer.isLineSupported(probeInfo)) {
                    items.add(new MixerDeviceItem(info, info.getName()));
                }
            } catch (Exception ignored) {
            }
        }
        deviceCombo.setItems(FXCollections.observableArrayList(items));
        if (!items.isEmpty()) {
            deviceCombo.getSelectionModel().select(0);
        }
    }

    public synchronized void startRecording() {
        if (recording.get()) {
            return;
        }
        stopPlayback();

        activeCaptureSource = getSelectedCaptureSource();
        Integer sr = sampleRateCombo.getValue();
        activeSampleRate = sr != null ? sr : 44100;
        activeChannels = channelsCombo.getSelectionModel().getSelectedIndex() == 1 ? 1 : 2;

        // Open Mic line first if MICROPHONE or MIX
        TargetDataLine micLine = null;
        int micChannelsActual = activeChannels;
        int micSampleRateActual = activeSampleRate;
        if (activeCaptureSource == CaptureSource.MICROPHONE || activeCaptureSource == CaptureSource.MIX) {
            try {
                MixerDeviceItem selectedDevice = deviceCombo.getValue();
                AudioFormat[] candidates = {
                        new AudioFormat(activeSampleRate, 16, activeChannels, true, false),
                        new AudioFormat(activeSampleRate, 16, 1, true, false),
                        new AudioFormat(44100f, 16, 1, true, false),
                        new AudioFormat(44100f, 16, 2, true, false)
                };
                for (AudioFormat fmt : candidates) {
                    try {
                        DataLine.Info info = new DataLine.Info(TargetDataLine.class, fmt);
                        TargetDataLine candidateLine;
                        if (selectedDevice != null && selectedDevice.getMixerInfo() != null) {
                            Mixer m = AudioSystem.getMixer(selectedDevice.getMixerInfo());
                            candidateLine = (TargetDataLine) m.getLine(info);
                        } else {
                            candidateLine = AudioSystem.getTargetDataLine(fmt);
                        }
                        candidateLine.open(fmt, 8192);
                        candidateLine.start();
                        micLine = candidateLine;
                        micChannelsActual = fmt.getChannels();
                        micSampleRateActual = (int) fmt.getSampleRate();
                        break;
                    } catch (Exception ignored) {
                    }
                }
                if (micLine == null) {
                    statusLabel.setText("Erreur : aucun périphérique microphone disponible.");
                    return;
                }
            } catch (Exception ex) {
                statusLabel.setText("Erreur ouverture micro : " + ex.getMessage());
                return;
            }
        }

        // Optional monitor output line
        SourceDataLine monitorLine = null;
        if (micLine != null && monitorMicCheck.isSelected()) {
            try {
                AudioFormat monFmt = new AudioFormat(micSampleRateActual, 16, micChannelsActual, true, false);
                monitorLine = AudioSystem.getSourceDataLine(monFmt);
                monitorLine.open(monFmt, 8192);
                monitorLine.start();
            } catch (Exception ignored) {
                monitorLine = null;
            }
        }

        synchronized (bufferLock) {
            recordedChunks.clear();
            totalRecordedFrames = 0;
        }
        markers.clear();
        updateMarkersLabel();
        synthTapQueue.clear();
        currentSampleData = null;
        currentManifest = null;
        currentSpectralModel = null;
        currentSpectralSummary = null;
        if (titleField.getText() == null || titleField.getText().isBlank()
                || titleField.getText().startsWith("Recording-")) {
            titleField.setText(generateDefaultTitle());
        }

        activeMicLine = micLine;
        activeMonitorLine = monitorLine;
        accumulatedActiveNanos = 0L;
        segmentStartNanos = System.nanoTime();
        paused.set(false);
        recording.set(true);

        // Register SoundProductionSystem PCM tap if SYNTH_OUTPUT or MIX
        if (activeCaptureSource == CaptureSource.SYNTH_OUTPUT || activeCaptureSource == CaptureSource.MIX) {
            SoundProductionSystem sps = app != null ? app.getSoundProductionSystem() : null;
            if (sps != null) {
                final int targetSr = activeSampleRate;
                final int targetCh = activeChannels;
                spsTapListener = (data, length) -> {
                    if (!recording.get() || paused.get()) {
                        return;
                    }
                    float[] converted = convertSpsStereo44100ToTarget(data, length, targetSr, targetCh);
                    if (converted.length > 0) {
                        synthTapQueue.add(converted);
                    }
                };
                sps.addPcmTapListener(spsTapListener);
            }
        }

        final TargetDataLine workerMicLine = micLine;
        final int workerMicCh = micChannelsActual;
        final int workerMicSr = micSampleRateActual;
        final CaptureSource workerSource = activeCaptureSource;
        final int workerTargetSr = activeSampleRate;
        final int workerTargetCh = activeChannels;

        captureThread = new Thread(() -> runCaptureLoop(
                workerSource, workerMicLine, workerMicSr, workerMicCh, workerTargetSr, workerTargetCh
        ), "E3Audio-Recorder-Capture");
        captureThread.setDaemon(true);
        captureThread.start();

        updateUiForRecordingState(true, false);
        statusLabel.setText("Enregistrement .e3audio en cours (" + activeCaptureSource.getLabel()
                + ", " + activeSampleRate + " Hz, " + activeChannels + " ch)...");
        if (app != null) {
            app.updateE3AudioRecordingState(true, "Enregistrement .e3audio en cours...");
        }
    }

    private void runCaptureLoop(
            CaptureSource source,
            TargetDataLine micLine,
            int micSr,
            int micCh,
            int targetSr,
            int targetCh
    ) {
        if (source == CaptureSource.MICROPHONE || source == CaptureSource.MIX) {
            final int micFrameBlock = 1024;
            final byte[] raw = new byte[micFrameBlock * micCh * 2];
            while (recording.get() && micLine != null) {
                int bytesRead = micLine.read(raw, 0, raw.length);
                if (bytesRead <= 0) {
                    continue;
                }

                float gain = (float) (gainSlider.getValue() / 100.0);
                float[] micFloat = convertPcm16ToTarget(raw, bytesRead, micSr, micCh, targetSr, targetCh, gain);
                int frames = micFloat.length / targetCh;

                if (activeMonitorLine != null && monitorMicCheck.isSelected()) {
                    try {
                        activeMonitorLine.write(raw, 0, bytesRead);
                    } catch (Exception ignored) {
                    }
                }

                if (paused.get()) {
                    synthTapQueue.clear();
                    updateLiveMeters(micFloat, targetCh);
                    continue;
                }

                float[] finalBlock = micFloat;
                if (source == CaptureSource.MIX) {
                    float[] synthMix = drainSynthFrames(frames * targetCh);
                    finalBlock = new float[micFloat.length];
                    for (int i = 0; i < micFloat.length; i++) {
                        float s = (i < synthMix.length) ? synthMix[i] : 0f;
                        finalBlock[i] = Math.max(-1f, Math.min(1f, micFloat[i] + s));
                    }
                }

                updateLiveMeters(finalBlock, targetCh);
                appendRecordedChunk(finalBlock, targetCh);
            }
        } else {
            // SYNTH_OUTPUT mode: drain synthTapQueue and pad silence on real-time wall clock when synth is idle
            long framesWritten = 0L;
            while (recording.get()) {
                if (paused.get()) {
                    synthTapQueue.clear();
                    decayLiveMeters();
                    try {
                        Thread.sleep(15);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                    continue;
                }

                float[] chunk;
                boolean hadAudio = false;
                while ((chunk = synthTapQueue.poll()) != null) {
                    hadAudio = true;
                    float gain = (float) (gainSlider.getValue() / 100.0);
                    if (Math.abs(gain - 1.0f) > 1e-3f) {
                        for (int i = 0; i < chunk.length; i++) {
                            chunk[i] = Math.max(-1f, Math.min(1f, chunk[i] * gain));
                        }
                    }
                    updateLiveMeters(chunk, targetCh);
                    appendRecordedChunk(chunk, targetCh);
                    framesWritten += (chunk.length / targetCh);
                }

                long elapsedNanos = getCurrentRecordingElapsedNanos();
                long targetFrames = (long) ((elapsedNanos / 1_000_000_000.0) * targetSr);
                long deficit = targetFrames - framesWritten;
                // Only pad silence if wall-clock is more than ~50ms ahead (idle between notes)
                if (!hadAudio && deficit > (targetSr / 20)) {
                    int padFrames = (int) Math.min(deficit, targetSr / 10);
                    float[] silence = new float[padFrames * targetCh];
                    appendRecordedChunk(silence, targetCh);
                    framesWritten += padFrames;
                    decayLiveMeters();
                }

                try {
                    Thread.sleep(12);
                } catch (InterruptedException ignored) {
                    break;
                }
            }
        }
    }

    private final List<Float> synthRemainder = new ArrayList<>();

    private float[] drainSynthFrames(int neededSamples) {
        float[] out = new float[neededSamples];
        int filled = 0;

        while (filled < neededSamples && !synthRemainder.isEmpty()) {
            out[filled++] = synthRemainder.remove(0);
        }

        while (filled < neededSamples) {
            float[] next = synthTapQueue.poll();
            if (next == null) {
                break;
            }
            int copy = Math.min(neededSamples - filled, next.length);
            System.arraycopy(next, 0, out, filled, copy);
            filled += copy;
            for (int i = copy; i < next.length; i++) {
                synthRemainder.add(next[i]);
            }
        }
        return out;
    }

    private void appendRecordedChunk(float[] chunk, int channels) {
        if (chunk == null || chunk.length == 0) return;
        synchronized (bufferLock) {
            recordedChunks.add(chunk);
            totalRecordedFrames += (chunk.length / channels);
        }
    }

    public void togglePause() {
        if (!recording.get()) return;
        if (!paused.get()) {
            accumulatedActiveNanos += (System.nanoTime() - segmentStartNanos);
            paused.set(true);
            updateUiForRecordingState(true, true);
            statusLabel.setText("Enregistrement en pause.");
        } else {
            segmentStartNanos = System.nanoTime();
            paused.set(false);
            updateUiForRecordingState(true, false);
            statusLabel.setText("Enregistrement repris...");
        }
    }

    public synchronized File stopRecording() {
        if (!recording.get()) {
            return null;
        }
        if (!paused.get()) {
            accumulatedActiveNanos += (System.nanoTime() - segmentStartNanos);
        }
        recording.set(false);
        paused.set(false);

        if (spsTapListener != null && app != null && app.getSoundProductionSystem() != null) {
            app.getSoundProductionSystem().removePcmTapListener(spsTapListener);
            spsTapListener = null;
        }

        if (activeMicLine != null) {
            try {
                activeMicLine.stop();
                activeMicLine.close();
            } catch (Exception ignored) {
            }
            activeMicLine = null;
        }

        if (activeMonitorLine != null) {
            try {
                activeMonitorLine.stop();
                activeMonitorLine.close();
            } catch (Exception ignored) {
            }
            activeMonitorLine = null;
        }

        if (captureThread != null) {
            try {
                captureThread.join(600);
            } catch (InterruptedException ignored) {
            }
            captureThread = null;
        }
        synthRemainder.clear();
        synthTapQueue.clear();
        livePeakL = 0f;
        livePeakR = 0f;
        liveRmsL = 0f;
        liveRmsR = 0f;
        drawLevelMeter(0f, 0f, 0f, 0f);

        SampleData built = buildSampleDataFromBuffer();
        updateUiForRecordingState(false, false);

        if (built == null || built.getFrameCount() == 0) {
            statusLabel.setText("Enregistrement arrêté (aucun échantillon capturé).");
            if (app != null) {
                app.updateE3AudioRecordingState(false, "Enregistrement arrêté (vide)");
            }
            redrawWaveformCanvas();
            return null;
        }

        this.currentSampleData = built;
        this.playbackFrameIndex.set(0);
        this.playbackSeekSlider.setValue(0.0);

        AudioRecorderUtils.AudioStats stats = computeStats(built);
        this.currentSpectralSummary = new SpectralSummaryManifest(0.0, stats.peak, stats.rmsDb, 2048);
        this.currentManifest = buildManifest(built, this.currentSpectralSummary);

        updateAudioStatsLabel();
        enableRecordedActions(true);
        redrawWaveformCanvas();

        File savedFile = null;
        if (autoSaveCheck.isSelected()) {
            savedFile = autoSaveE3Audio();
        } else {
            statusLabel.setText("Enregistrement prêt (" + String.format(Locale.US, "%.2f s",
                    built.getFrameCount() / (double) built.getSampleRate()) + ") — Cliquez sur 'Save .e3audio...'");
        }

        if (analyzeSpectralCheck.isSelected()) {
            analyzeCurrentSampleAsync(savedFile);
        }

        if (app != null) {
            String msg = savedFile != null
                    ? ".e3audio enregistré : " + savedFile.getName()
                    : "Capture .e3audio prête";
            app.updateE3AudioRecordingState(false, msg);
        }
        return savedFile;
    }

    private File autoSaveE3Audio() {
        if (currentSampleData == null || currentSampleData.getFrameCount() == 0) {
            return null;
        }
        File dir = new File("recordings");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        String rawTitle = titleField.getText() != null ? titleField.getText().trim() : "";
        if (rawTitle.isEmpty()) {
            rawTitle = generateDefaultTitle();
            titleField.setText(rawTitle);
        }
        String safeName = sanitizeFileName(rawTitle);
        File target = new File(dir, safeName + ".e3audio");
        if (target.exists()) {
            target = new File(dir, safeName + "-" + System.currentTimeMillis() + ".e3audio");
        }
        try {
            currentManifest = buildManifest(currentSampleData, currentSpectralSummary);
            E3AudioWriter.write(target, new E3AudioData(currentManifest, currentSampleData));
            lastSavedE3AudioFile = target;
            statusLabel.setText("Enregistré : " + target.getPath()
                    + String.format(Locale.US, " (%.2f s)", currentSampleData.getFrameCount() / (double) currentSampleData.getSampleRate()));
            return target;
        } catch (Exception ex) {
            statusLabel.setText("Erreur sauvegarde .e3audio : " + ex.getMessage());
            ex.printStackTrace();
            return null;
        }
    }

    private void analyzeCurrentSampleAsync(File autoSavedFile) {
        final SampleData sample = currentSampleData;
        if (sample == null || sample.getFrameCount() < 512) return;

        Task<SpectralAnalysisOutput> task = new Task<>() {
            @Override
            protected SpectralAnalysisOutput call() {
                float[] mono = FourierPanel.extractMono(sample);
                int win = mono.length >= 2048 ? 2048 : 512;
                SpectralModel model = SignalAnalyzer.analyze(mono, sample.getSampleRate(), win, win / 4);
                double domFreq = 0.0;
                if (!model.getFrames().isEmpty()) {
                    SpectralModelFrame mid = model.getFrames().get(model.getFrames().size() / 2);
                    List<SinusoidalComponent> comps = mid.getComponents();
                    if (!comps.isEmpty()) {
                        domFreq = comps.get(0).getFrequency();
                    }
                }
                AudioRecorderUtils.AudioStats stats = computeStats(sample);
                SpectralSummaryManifest summary = new SpectralSummaryManifest(domFreq, stats.peak, stats.rmsDb, win);
                return new SpectralAnalysisOutput(model, summary);
            }
        };

        task.setOnSucceeded(e -> {
            SpectralAnalysisOutput out = task.getValue();
            this.currentSpectralModel = out.model;
            this.currentSpectralSummary = out.summary;
            this.currentManifest = buildManifest(sample, out.summary);
            if (autoSavedFile != null && autoSavedFile.exists()) {
                try {
                    E3AudioWriter.write(autoSavedFile, new E3AudioData(this.currentManifest, sample));
                } catch (Exception ignored) {
                }
            }
            updateAudioStatsLabel();
            redrawWaveformCanvas();
        });

        Thread t = new Thread(task, "E3Audio-Spectral-Analyzer");
        t.setDaemon(true);
        t.start();
    }

    private SampleData buildSampleDataFromBuffer() {
        float[] interleaved;
        int frames;
        int sr;
        int ch;
        synchronized (bufferLock) {
            if (totalRecordedFrames <= 0 || recordedChunks.isEmpty()) {
                return null;
            }
            frames = totalRecordedFrames;
            sr = activeSampleRate;
            ch = activeChannels;
            interleaved = new float[frames * ch];
            int offset = 0;
            for (float[] chunk : recordedChunks) {
                System.arraycopy(chunk, 0, interleaved, offset, chunk.length);
                offset += chunk.length;
            }
        }
        int rootMidi = getSelectedRootMidi();
        return new SampleData(interleaved, sr, ch, rootMidi);
    }

    private E3AudioManifest buildManifest(SampleData sample, SpectralSummaryManifest spectral) {
        String sourceId = (currentManifest != null && currentManifest.getSource() != null && !currentManifest.getSource().isBlank() && recording.get() == false && recordedChunks.isEmpty())
                ? currentManifest.getSource()
                : activeCaptureSource.getId();
        return buildManifest(sample, spectral, sourceId);
    }

    private E3AudioManifest buildManifest(SampleData sample, SpectralSummaryManifest spectral, String sourceTag) {
        String title = titleField.getText() != null && !titleField.getText().isBlank()
                ? titleField.getText().trim()
                : generateDefaultTitle();
        String author = authorField.getText() != null ? authorField.getText().trim() : "Empty3";
        double duration = sample.getFrameCount() / (double) sample.getSampleRate();

        List<AudioMarkerManifest> markerCopy;
        synchronized (markers) {
            markerCopy = new ArrayList<>(markers);
        }

        LoopManifest loopManifest = null;
        if (app != null && app.getSampler() != null && app.getSampler().getLoopRegion() != null) {
            LoopRegion lr = app.getSampler().getLoopRegion();
            loopManifest = new LoopManifest(lr.getEnabled(), lr.getStartFrame(), lr.getEndFrame());
        }

        AdsrManifest adsrManifest = null;
        if (app != null && app.getSampler() != null) {
            adsrManifest = new AdsrManifest(
                    app.getSampler().getAttack(),
                    app.getSampler().getDecay(),
                    app.getSampler().getSustain(),
                    app.getSampler().getRelease()
            );
        }

        String resolvedSource = (sourceTag != null && !sourceTag.isBlank()) ? sourceTag : activeCaptureSource.getId();
        return new E3AudioManifest(
                "e3audio",
                1,
                title,
                author,
                Instant.now().toString(),
                resolvedSource,
                sample.getSampleRate(),
                sample.getChannels(),
                16,
                sample.getFrameCount(),
                duration,
                getSelectedRootMidi(),
                (float) (gainSlider.getValue() / 100.0),
                "audio/recording.wav",
                markerCopy,
                loopManifest,
                adsrManifest,
                spectral
        );
    }

    public void startPlayback() {
        if (recording.get() || currentSampleData == null || currentSampleData.getFrameCount() == 0) {
            return;
        }
        if (playingBack.get()) {
            return;
        }

        final SampleData sample = currentSampleData;
        if (playbackFrameIndex.get() >= sample.getFrameCount() - 1) {
            playbackFrameIndex.set(0);
        }

        playingBack.set(true);
        playBtn.setDisable(true);
        stopPlayBtn.setDisable(false);
        recordBtn.setDisable(true);

        playbackThread = new Thread(() -> {
            AudioFormat fmt = new AudioFormat(sample.getSampleRate(), 16, sample.getChannels(), true, false);
            SourceDataLine line = null;
            try {
                line = AudioSystem.getSourceDataLine(fmt);
                line.open(fmt, 8192);
                line.start();
                activePlaybackLine = line;

                int channels = sample.getChannels();
                int totalFrames = sample.getFrameCount();
                int blockFrames = 1024;
                byte[] pcm = new byte[blockFrames * channels * 2];

                while (playingBack.get()) {
                    int startFrame = playbackFrameIndex.get();
                    if (startFrame >= totalFrames) {
                        break;
                    }
                    int count = Math.min(blockFrames, totalFrames - startFrame);
                    for (int f = 0; f < count; f++) {
                        for (int ch = 0; ch < channels; ch++) {
                            float val = Math.max(-1f, Math.min(1f, sample.getSample(startFrame + f, ch)));
                            short s = (short) (val * 32767f);
                            int idx = (f * channels + ch) * 2;
                            pcm[idx] = (byte) (s & 0xff);
                            pcm[idx + 1] = (byte) ((s >> 8) & 0xff);
                        }
                    }
                    line.write(pcm, 0, count * channels * 2);
                    playbackFrameIndex.set(startFrame + count);
                }
                if (playingBack.get() && line.isOpen()) {
                    line.drain();
                }
            } catch (Exception ex) {
                Platform.runLater(() -> statusLabel.setText("Erreur lecture : " + ex.getMessage()));
            } finally {
                if (line != null) {
                    try {
                        line.stop();
                        line.close();
                    } catch (Exception ignored) {
                    }
                }
                activePlaybackLine = null;
                boolean finishedNaturally = playingBack.get()
                        && playbackFrameIndex.get() >= sample.getFrameCount();
                playingBack.set(false);
                Platform.runLater(() -> {
                    if (finishedNaturally) {
                        playbackFrameIndex.set(0);
                        playbackSeekSlider.setValue(0.0);
                    }
                    playBtn.setDisable(currentSampleData == null);
                    stopPlayBtn.setDisable(true);
                    recordBtn.setDisable(false);
                    redrawWaveformCanvas();
                    updateTimerText();
                });
            }
        }, "E3Audio-Playback");
        playbackThread.setDaemon(true);
        playbackThread.start();
    }

    public void stopPlayback() {
        playingBack.set(false);
        if (activePlaybackLine != null) {
            try {
                activePlaybackLine.stop();
                activePlaybackLine.close();
            } catch (Exception ignored) {
            }
            activePlaybackLine = null;
        }
        if (playbackThread != null && playbackThread != Thread.currentThread()) {
            try {
                playbackThread.join(400);
            } catch (InterruptedException ignored) {
            }
            playbackThread = null;
        }
        playBtn.setDisable(currentSampleData == null);
        stopPlayBtn.setDisable(true);
        recordBtn.setDisable(false);
        redrawWaveformCanvas();
    }

    public void clearRecording() {
        if (recording.get()) {
            stopRecording();
        }
        stopPlayback();
        synchronized (bufferLock) {
            recordedChunks.clear();
            totalRecordedFrames = 0;
        }
        markers.clear();
        updateMarkersLabel();
        currentSampleData = null;
        currentManifest = null;
        currentSpectralModel = null;
        currentSpectralSummary = null;
        lastSavedE3AudioFile = null;
        lastInlineAnalysisResult = null;
        geminiApplyAnalysisBtn.setDisable(true);
        geminiInlineResultArea.clear();
        playbackFrameIndex.set(0);
        playbackSeekSlider.setValue(0.0);
        accumulatedActiveNanos = 0L;
        enableRecordedActions(false);
        timerLabel.setText("00:00.00");
        audioStatsLabel.setText("No recording loaded");
        statusLabel.setText("Effacé — Prêt pour un nouvel enregistrement .e3audio");
        drawLevelMeter(0f, 0f, 0f, 0f);
        redrawWaveformCanvas();
    }

    private void saveE3AudioAsDialog() {
        if (currentSampleData == null || currentSampleData.getFrameCount() == 0) {
            return;
        }
        FileChooser fc = new FileChooser();
        fc.setTitle("Save recording as .e3audio");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Empty3 Audio (*.e3audio)", "*.e3audio"));
        File recDir = new File("recordings");
        fc.setInitialDirectory((recDir.isDirectory() ? recDir : new File(".")).getAbsoluteFile());
        String baseName = sanitizeFileName(titleField.getText() != null && !titleField.getText().isBlank()
                ? titleField.getText().trim()
                : generateDefaultTitle());
        fc.setInitialFileName(baseName + ".e3audio");

        File chosen = fc.showSaveDialog(getScene() != null ? getScene().getWindow() : null);
        if (chosen == null) return;
        if (!chosen.getName().toLowerCase(Locale.ROOT).endsWith(".e3audio")) {
            chosen = new File(chosen.getParentFile(), chosen.getName() + ".e3audio");
        }

        try {
            currentManifest = buildManifest(currentSampleData, currentSpectralSummary);
            E3AudioWriter.write(chosen, new E3AudioData(currentManifest, currentSampleData));
            lastSavedE3AudioFile = chosen;
            statusLabel.setText("Sauvegardé : " + chosen.getAbsolutePath());
        } catch (Exception ex) {
            statusLabel.setText("Erreur sauvegarde .e3audio : " + ex.getMessage());
            ex.printStackTrace();
        }
    }

    private void openE3AudioDialog() {
        if (recording.get()) return;
        stopPlayback();

        FileChooser fc = new FileChooser();
        fc.setTitle("Open .e3audio file");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Empty3 Audio (*.e3audio)", "*.e3audio"));
        File recDir = new File("recordings");
        fc.setInitialDirectory((recDir.isDirectory() ? recDir : new File(".")).getAbsoluteFile());

        File chosen = fc.showOpenDialog(getScene() != null ? getScene().getWindow() : null);
        if (chosen == null) return;

        try {
            E3AudioData data = E3AudioLoader.load(chosen);
            loadE3AudioData(data, chosen);
        } catch (Exception ex) {
            statusLabel.setText("Erreur ouverture .e3audio : " + ex.getMessage());
            ex.printStackTrace();
        }
    }

    public void loadE3AudioData(E3AudioData data, File sourceFile) {
        if (data == null) return;
        E3AudioManifest m = data.getManifest();
        SampleData s = data.getSampleData();

        this.currentManifest = m;
        this.currentSampleData = s;
        this.currentSpectralModel = null;
        this.currentSpectralSummary = m.getSpectralSummary();
        this.lastSavedE3AudioFile = sourceFile;

        titleField.setText(m.getTitle());
        authorField.setText(m.getAuthor());
        int root = Math.max(0, Math.min(127, m.getRootMidi()));
        if (root < rootNoteCombo.getItems().size()) {
            rootNoteCombo.getSelectionModel().select(root);
        }
        markers.clear();
        markers.addAll(m.getMarkers());
        updateMarkersLabel();

        playbackFrameIndex.set(0);
        playbackSeekSlider.setValue(0.0);
        enableRecordedActions(true);
        updateAudioStatsLabel();
        updateTimerText();
        redrawWaveformCanvas();
        statusLabel.setText("Chargé : " + (sourceFile != null ? sourceFile.getName() : m.getTitle())
                + " (" + m.getSource() + ", " + s.getSampleRate() + " Hz)");

        if (analyzeSpectralCheck.isSelected()) {
            analyzeCurrentSampleAsync(null);
        }
    }

    private void exportWavDialog() {
        if (currentSampleData == null || currentSampleData.getFrameCount() == 0) {
            return;
        }
        FileChooser fc = new FileChooser();
        fc.setTitle("Export recording as .wav");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("WAV Audio (*.wav)", "*.wav"));
        File recDir = new File("recordings");
        fc.setInitialDirectory((recDir.isDirectory() ? recDir : new File(".")).getAbsoluteFile());
        String baseName = sanitizeFileName(titleField.getText() != null && !titleField.getText().isBlank()
                ? titleField.getText().trim()
                : generateDefaultTitle());
        fc.setInitialFileName(baseName + ".wav");

        File chosen = fc.showSaveDialog(getScene() != null ? getScene().getWindow() : null);
        if (chosen == null) return;
        if (!chosen.getName().toLowerCase(Locale.ROOT).endsWith(".wav")) {
            chosen = new File(chosen.getParentFile(), chosen.getName() + ".wav");
        }

        try (FileOutputStream fos = new FileOutputStream(chosen)) {
            WavWriter.write(fos, currentSampleData, 16);
            statusLabel.setText("Exporté WAV : " + chosen.getAbsolutePath());
        } catch (Exception ex) {
            statusLabel.setText("Erreur export WAV : " + ex.getMessage());
        }
    }

    private void addMarkerAtCurrentPosition() {
        int frame;
        int sr;
        if (recording.get()) {
            synchronized (bufferLock) {
                frame = totalRecordedFrames;
                sr = activeSampleRate;
            }
        } else if (currentSampleData != null) {
            frame = playbackFrameIndex.get();
            sr = currentSampleData.getSampleRate();
        } else {
            return;
        }
        double sec = frame / (double) Math.max(1, sr);
        String rawLabel = markerLabelField.getText() != null ? markerLabelField.getText().trim() : "";
        String label = rawLabel.isEmpty() ? ("M" + (markers.size() + 1)) : rawLabel;
        markers.add(new AudioMarkerManifest(label, frame, sec));
        markerLabelField.clear();
        updateMarkersLabel();
        redrawWaveformCanvas();
    }

    private void updateMarkersLabel() {
        markersInfoLabel.setText("Markers: " + markers.size());
    }

    private void sendCurrentSampleToSampler() {
        if (app == null || currentSampleData == null) return;
        SampleData sampleWithRoot = new SampleData(
                currentSampleData.getSamples(),
                currentSampleData.getSampleRate(),
                currentSampleData.getChannels(),
                getSelectedRootMidi()
        );
        String name = titleField.getText() != null && !titleField.getText().isBlank()
                ? titleField.getText().trim()
                : "RecordedSample";
        app.applyTransformedRootSample(sampleWithRoot, currentSpectralModel, name + " [.e3audio]", true);
    }

    private void sendCurrentSampleToFourier() {
        if (app == null || currentSampleData == null) return;
        SampleData sampleWithRoot = new SampleData(
                currentSampleData.getSamples(),
                currentSampleData.getSampleRate(),
                currentSampleData.getChannels(),
                getSelectedRootMidi()
        );
        String name = titleField.getText() != null && !titleField.getText().isBlank()
                ? titleField.getText().trim()
                : "RecordedSample";
        app.openSampleInFourierEngine(sampleWithRoot, name + ".e3audio");
    }

    public SampleData getCurrentSampleData() {
        return currentSampleData;
    }

    public void loadExternalSample(SampleData sample, String title, String sourceTag) {
        if (sample == null || sample.getFrameCount() == 0) {
            return;
        }
        if (recording.get()) {
            stopRecording();
        }
        stopPlayback();

        synchronized (bufferLock) {
            recordedChunks.clear();
            totalRecordedFrames = 0;
        }
        markers.clear();
        updateMarkersLabel();

        String resolvedTitle = (title != null && !title.isBlank()) ? title.trim() : generateDefaultTitle();
        titleField.setText(resolvedTitle);
        if ("GEMINI_AI".equalsIgnoreCase(sourceTag)) {
            authorField.setText("Gemini AI");
        }

        int root = Math.max(0, Math.min(127, sample.getRootMidi()));
        if (root < rootNoteCombo.getItems().size()) {
            rootNoteCombo.getSelectionModel().select(root);
        }

        this.currentSampleData = sample;
        this.currentSpectralModel = null;
        this.currentSpectralSummary = null;
        this.lastSavedE3AudioFile = null;
        this.currentManifest = buildManifest(
                sample,
                null,
                (sourceTag != null && !sourceTag.isBlank()) ? sourceTag : activeCaptureSource.getId()
        );

        playbackFrameIndex.set(0);
        playbackSeekSlider.setValue(0.0);
        enableRecordedActions(true);
        updateAudioStatsLabel();
        updateTimerText();
        redrawWaveformCanvas();
        statusLabel.setText("Audio importé (" + (sourceTag != null && !sourceTag.isBlank() ? sourceTag : "External")
                + ") : " + resolvedTitle);

        if (analyzeSpectralCheck.isSelected()) {
            analyzeCurrentSampleAsync(null);
        }
    }

    public void applyGeminiAnalysis(GeminiAudioAnalysisResult result) {
        if (result == null) {
            return;
        }
        String currentTitle = titleField.getText() != null ? titleField.getText().trim() : "";
        if ((currentTitle.isEmpty() || currentTitle.startsWith("Recording-"))
                && result.getSuggestedTitle() != null && !result.getSuggestedTitle().isBlank()) {
            titleField.setText(result.getSuggestedTitle().trim());
        }

        int rootMidi = Math.max(0, Math.min(127, result.getEstimatedRootMidi()));
        if (rootMidi < rootNoteCombo.getItems().size()) {
            rootNoteCombo.getSelectionModel().select(rootMidi);
        }

        if (currentSampleData != null) {
            currentSampleData = new SampleData(
                    currentSampleData.getSamples(),
                    currentSampleData.getSampleRate(),
                    currentSampleData.getChannels(),
                    rootMidi
            );
        }

        if (result.getSuggestedMarkers() != null && !result.getSuggestedMarkers().isEmpty()) {
            markers.clear();
            int sr = currentSampleData != null ? currentSampleData.getSampleRate() : activeSampleRate;
            int maxFrame = currentSampleData != null ? Math.max(0, currentSampleData.getFrameCount() - 1) : Integer.MAX_VALUE;
            for (AudioMarkerManifest m : result.getSuggestedMarkers()) {
                int frame = (int) Math.round(m.getTimeSeconds() * sr);
                frame = Math.max(0, Math.min(maxFrame, frame));
                markers.add(new AudioMarkerManifest(m.getLabel(), frame, m.getTimeSeconds()));
            }
            updateMarkersLabel();
        }

        if (currentSampleData != null) {
            currentManifest = buildManifest(currentSampleData, currentSpectralSummary);
        }
        updateAudioStatsLabel();
        redrawWaveformCanvas();
        statusLabel.setText("Analyse Gemini appliquée — Root MIDI " + rootMidi
                + " (" + result.getEstimatedNoteName() + "), " + markers.size() + " marqueurs.");
    }

    private String resolveRecorderGeminiApiKey() {
        String key = GeminiAudioHelper.resolveApiKey(geminiApiKeyField.getText());
        if (key.isEmpty() && app != null && app.getGeminiAudioPanel() != null) {
            key = app.getGeminiAudioPanel().getEffectiveApiKey();
        }
        return key;
    }

    private void generateGeminiAudioIntoRecorder() {
        if (recording.get()) {
            statusLabel.setText("Arrêtez l'enregistrement avant de générer un sample Gemini.");
            return;
        }
        String key = resolveRecorderGeminiApiKey();
        if (key.isEmpty()) {
            statusLabel.setText("Clé API Gemini manquante (saisissez-la ou définissez GEMINI_API_KEY).");
            return;
        }
        String prompt = geminiPromptField.getText() != null ? geminiPromptField.getText().trim() : "";
        if (prompt.isEmpty()) {
            statusLabel.setText("Entrez un prompt pour générer l'audio Gemini.");
            return;
        }

        String model = GeminiAudioHelper.TTS_MODELS.get(0);
        String voice = geminiVoiceCombo.getValue() != null ? geminiVoiceCombo.getValue() : "Kore";
        int targetSr = sampleRateCombo.getValue() != null ? sampleRateCombo.getValue() : 44100;
        int targetCh = channelsCombo.getSelectionModel().getSelectedIndex() == 1 ? 1 : 2;
        int rootMidi = getSelectedRootMidi();

        geminiGenerateBtn.setDisable(true);
        statusLabel.setText("Génération Gemini AI (" + voice + ") en cours...");

        Task<GeminiAudioGenerationResult> task = new Task<>() {
            @Override
            protected GeminiAudioGenerationResult call() {
                return GeminiAudioClient.generateSpeechOrAudio(
                        key, model, prompt, voice, null, targetSr, targetCh, rootMidi
                );
            }
        };

        task.setOnSucceeded(e -> {
            geminiGenerateBtn.setDisable(recording.get());
            GeminiAudioGenerationResult res = task.getValue();
            loadExternalSample(res.getSampleData(), "Gemini-" + res.getVoiceName(), "GEMINI_AI");
            statusLabel.setText("Audio Gemini généré et chargé dans le Recorder ("
                    + targetSr + " Hz, " + targetCh + " ch) — prêt pour .e3audio / Sampler / Fourier.");
        });

        task.setOnFailed(e -> {
            geminiGenerateBtn.setDisable(recording.get());
            Throwable ex = task.getException();
            statusLabel.setText("Erreur génération Gemini : " + (ex != null ? ex.getMessage() : "inconnue"));
        });

        Thread t = new Thread(task, "Recorder-Gemini-TTS");
        t.setDaemon(true);
        t.start();
    }

    private void analyzeTakeInlineWithGemini() {
        if (currentSampleData == null || currentSampleData.getFrameCount() == 0) {
            return;
        }
        String key = resolveRecorderGeminiApiKey();
        if (key.isEmpty()) {
            statusLabel.setText("Clé API Gemini manquante (saisissez-la ou définissez GEMINI_API_KEY).");
            return;
        }
        String model = GeminiAudioHelper.ANALYSIS_MODELS.get(0);
        String question = geminiQuestionField.getText() != null ? geminiQuestionField.getText() : "";
        final SampleData sample = currentSampleData;

        geminiInlineAnalyzeBtn.setDisable(true);
        statusLabel.setText("Analyse Gemini du take en cours...");

        Task<GeminiAudioAnalysisResult> task = new Task<>() {
            @Override
            protected GeminiAudioAnalysisResult call() {
                return GeminiAudioClient.analyzeAudio(key, model, sample, question);
            }
        };

        task.setOnSucceeded(e -> {
            geminiInlineAnalyzeBtn.setDisable(currentSampleData == null || recording.get());
            GeminiAudioAnalysisResult res = task.getValue();
            lastInlineAnalysisResult = res;
            geminiApplyAnalysisBtn.setDisable(false);

            StringBuilder sb = new StringBuilder();
            sb.append("Summary: ").append(res.getSummary()).append('\n');
            sb.append("Instrument: ").append(res.getDetectedInstrument())
                    .append(" | Root: ").append(res.getEstimatedNoteName())
                    .append(" (MIDI ").append(res.getEstimatedRootMidi()).append(")")
                    .append(" | Markers: ").append(res.getSuggestedMarkers().size());
            if (!res.getTimbreDescription().isBlank()) {
                sb.append("\nTimbre: ").append(res.getTimbreDescription());
            }
            geminiInlineResultArea.setText(sb.toString());
            statusLabel.setText("Analyse Gemini terminée — cliquez 'Apply Root & Markers' pour appliquer.");
        });

        task.setOnFailed(e -> {
            geminiInlineAnalyzeBtn.setDisable(currentSampleData == null || recording.get());
            Throwable ex = task.getException();
            statusLabel.setText("Erreur analyse Gemini : " + (ex != null ? ex.getMessage() : "inconnue"));
        });

        Thread t = new Thread(task, "Recorder-Gemini-Analyze");
        t.setDaemon(true);
        t.start();
    }

    private int getSelectedRootMidi() {
        MidiNoteItem item = rootNoteCombo.getValue();
        return item != null ? item.getMidi() : 60;
    }

    private void enableRecordedActions(boolean enabled) {
        playBtn.setDisable(!enabled || recording.get());
        saveE3AudioBtn.setDisable(!enabled);
        exportWavBtn.setDisable(!enabled);
        sendToSamplerBtn.setDisable(!enabled);
        sendToFourierBtn.setDisable(!enabled);
        analyzeGeminiBtn.setDisable(!enabled);
        geminiInlineAnalyzeBtn.setDisable(!enabled);
        playbackSeekSlider.setDisable(!enabled);
    }

    private void updateUiForRecordingState(boolean isRec, boolean isPaused) {
        if (isRec) {
            recordBtn.setText("■ Stop Record");
            recordBtn.setStyle(getRecordActiveStyle());
            pauseBtn.setDisable(false);
            pauseBtn.setText(isPaused ? "▶ Resume" : "⏸ Pause");
            playBtn.setDisable(true);
            stopPlayBtn.setDisable(true);
            saveE3AudioBtn.setDisable(true);
            openE3AudioBtn.setDisable(true);
            exportWavBtn.setDisable(true);
            sendToSamplerBtn.setDisable(true);
            sendToFourierBtn.setDisable(true);
            analyzeGeminiBtn.setDisable(true);
            geminiInlineAnalyzeBtn.setDisable(true);
            geminiGenerateBtn.setDisable(true);
            geminiApplyAnalysisBtn.setDisable(true);
            playbackSeekSlider.setDisable(true);
        } else {
            recordBtn.setText("● Record");
            recordBtn.setStyle(getRecordIdleStyle());
            pauseBtn.setDisable(true);
            pauseBtn.setText("⏸ Pause");
            openE3AudioBtn.setDisable(false);
            geminiGenerateBtn.setDisable(false);
            geminiApplyAnalysisBtn.setDisable(lastInlineAnalysisResult == null);
        }
        updateSourceControlAvailability();
    }

    private void startUiRefreshTimer() {
        uiRefreshTimer = new AnimationTimer() {
            @Override
            public void handle(long now) {
                if (now - lastRedrawNanos < 33_000_000L) {
                    return;
                }
                lastRedrawNanos = now;

                if (recording.get()) {
                    drawLevelMeter(livePeakL, livePeakR, liveRmsL, liveRmsR);
                    updateTimerText();
                    redrawWaveformCanvas();
                } else if (playingBack.get()) {
                    updateTimerText();
                    if (currentSampleData != null && currentSampleData.getFrameCount() > 0) {
                        double ratio = playbackFrameIndex.get() / (double) currentSampleData.getFrameCount();
                        playbackSeekSlider.setValue(Math.max(0.0, Math.min(1.0, ratio)));
                    }
                    redrawWaveformCanvas();
                }
            }
        };
        uiRefreshTimer.start();
    }

    private long getCurrentRecordingElapsedNanos() {
        if (!recording.get()) {
            return accumulatedActiveNanos;
        }
        if (paused.get()) {
            return accumulatedActiveNanos;
        }
        return accumulatedActiveNanos + Math.max(0L, System.nanoTime() - segmentStartNanos);
    }

    private void updateTimerText() {
        if (recording.get()) {
            double sec = getCurrentRecordingElapsedNanos() / 1_000_000_000.0;
            timerLabel.setText(formatDuration(sec));
        } else if (currentSampleData != null && currentSampleData.getFrameCount() > 0) {
            double total = currentSampleData.getFrameCount() / (double) currentSampleData.getSampleRate();
            double cur = playbackFrameIndex.get() / (double) currentSampleData.getSampleRate();
            timerLabel.setText(formatDuration(cur) + " / " + formatDuration(total));
        } else {
            timerLabel.setText("00:00.00");
        }
    }

    private void updateAudioStatsLabel() {
        if (currentSampleData == null) {
            audioStatsLabel.setText("No recording loaded");
            return;
        }
        double dur = currentSampleData.getFrameCount() / (double) currentSampleData.getSampleRate();
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US, "%d Hz | %d ch | %d frames | %.2f s",
                currentSampleData.getSampleRate(),
                currentSampleData.getChannels(),
                currentSampleData.getFrameCount(),
                dur));
        if (currentSpectralSummary != null) {
            sb.append(String.format(Locale.US, " | Peak: %.2f | RMS: %.1f dB",
                    currentSpectralSummary.getPeakAmplitude(),
                    currentSpectralSummary.getRmsDb()));
            if (currentSpectralSummary.getDominantFrequencyHz() > 1.0) {
                sb.append(String.format(Locale.US, " | Dominant: %.1f Hz",
                        currentSpectralSummary.getDominantFrequencyHz()));
            }
        }
        audioStatsLabel.setText(sb.toString());
    }

    private void updateLiveMeters(float[] samples, int channels) {
        if (samples == null || samples.length == 0) return;
        float peakL = 0f;
        float peakR = 0f;
        double sumSqL = 0.0;
        double sumSqR = 0.0;
        int frames = samples.length / channels;
        for (int f = 0; f < frames; f++) {
            float l = Math.abs(samples[f * channels]);
            float r = channels > 1 ? Math.abs(samples[f * channels + 1]) : l;
            if (l > peakL) peakL = l;
            if (r > peakR) peakR = r;
            sumSqL += l * l;
            sumSqR += r * r;
        }
        livePeakL = Math.max(peakL, livePeakL * 0.7f);
        livePeakR = Math.max(peakR, livePeakR * 0.7f);
        liveRmsL = (float) Math.sqrt(sumSqL / Math.max(1, frames));
        liveRmsR = (float) Math.sqrt(sumSqR / Math.max(1, frames));
    }

    private void decayLiveMeters() {
        livePeakL *= 0.75f;
        livePeakR *= 0.75f;
        liveRmsL *= 0.75f;
        liveRmsR *= 0.75f;
    }

    private void drawLevelMeter(float peakL, float peakR, float rmsL, float rmsR) {
        GraphicsContext gc = meterCanvas.getGraphicsContext2D();
        double w = meterCanvas.getWidth();
        double h = meterCanvas.getHeight();

        gc.setFill(Color.web("#0d1117"));
        gc.fillRect(0, 0, w, h);
        gc.setStroke(Color.web("#30363d"));
        gc.strokeRect(0.5, 0.5, w - 1, h - 1);

        drawMeterBar(gc, "L", 6, 5, w - 12, 11, rmsL, peakL);
        drawMeterBar(gc, "R", 6, 20, w - 12, 11, rmsR, peakR);
    }

    private void drawMeterBar(GraphicsContext gc, String chLabel, double x, double y, double w, double h, float rms, float peak) {
        gc.setFill(Color.web("#8b949e"));
        gc.fillText(chLabel, x, y + h - 1);
        double barX = x + 16;
        double barW = w - 16;

        gc.setFill(Color.web("#21262d"));
        gc.fillRect(barX, y, barW, h);

        double rmsNorm = amplitudeToMeterNorm(rms);
        double peakNorm = amplitudeToMeterNorm(peak);
        double fillW = rmsNorm * barW;

        Color barColor = peak > 0.92f
                ? Color.web("#f85149")
                : (peak > 0.65f ? Color.web("#d29922") : Color.web("#3fb950"));
        gc.setFill(barColor);
        gc.fillRect(barX, y + 1, fillW, h - 2);

        if (peakNorm > 0.01) {
            double px = barX + Math.min(barW - 2, peakNorm * barW);
            gc.setFill(peak > 0.95f ? Color.web("#ff7b72") : Color.web("#f0f6fc"));
            gc.fillRect(px, y, 2, h);
        }
    }

    private static double amplitudeToMeterNorm(float amp) {
        if (amp <= 1e-5f) return 0.0;
        double db = 20.0 * Math.log10(amp);
        return Math.max(0.0, Math.min(1.0, (db + 60.0) / 60.0));
    }

    private void redrawWaveformCanvas() {
        if (recording.get()) {
            drawLiveRecordingWaveform();
            return;
        }
        if (showSpectrumCheck.isSelected() && currentSampleData != null) {
            if (currentSpectralModel == null) {
                float[] mono = FourierPanel.extractMono(currentSampleData);
                int win = mono.length >= 2048 ? 2048 : 512;
                currentSpectralModel = SignalAnalyzer.analyze(mono, currentSampleData.getSampleRate(), win, win / 4);
            }
            String title = "Spectre FFT — " + (titleField.getText() != null ? titleField.getText() : "Recording");
            FourierPanel.drawSpectrum(waveformCanvas, currentSpectralModel, title);
            return;
        }

        String label = currentSampleData != null
                ? (titleField.getText() != null && !titleField.getText().isBlank() ? titleField.getText() : "Recording")
                : "Audio Recorder (.e3audio) — Click '● Record' to capture Mic, Synth, or Mix";
        SamplerWizardDialog.drawWaveform(waveformCanvas, currentSampleData, null, label);

        if (currentSampleData != null && currentSampleData.getFrameCount() > 0) {
            GraphicsContext gc = waveformCanvas.getGraphicsContext2D();
            double w = waveformCanvas.getWidth();
            double h = waveformCanvas.getHeight();
            int totalFrames = currentSampleData.getFrameCount();

            // Draw markers
            synchronized (markers) {
                for (AudioMarkerManifest m : markers) {
                    double mx = (m.getFrame() / (double) totalFrames) * w;
                    gc.setStroke(Color.web("#d29922"));
                    gc.setLineWidth(1.5);
                    gc.strokeLine(mx, 0, mx, h);
                    gc.setFill(Color.web("#f2cc60"));
                    gc.fillText(m.getLabel(), Math.min(w - 60, mx + 4), 34);
                }
            }

            // Draw playhead
            int playFrame = playbackFrameIndex.get();
            if (playFrame > 0 && playFrame < totalFrames) {
                double px = (playFrame / (double) totalFrames) * w;
                gc.setStroke(Color.web("#ff7b72"));
                gc.setLineWidth(2.0);
                gc.strokeLine(px, 0, px, h);
            }
        }
    }

    private void drawLiveRecordingWaveform() {
        GraphicsContext gc = waveformCanvas.getGraphicsContext2D();
        double w = waveformCanvas.getWidth();
        double h = waveformCanvas.getHeight();

        gc.setFill(Color.web("#161b22"));
        gc.fillRect(0, 0, w, h);
        gc.setStroke(Color.web("#30363d"));
        gc.strokeLine(0, h / 2.0, w, h / 2.0);
        gc.strokeRect(0.5, 0.5, w - 1, h - 1);

        List<float[]> chunksCopy;
        int framesCopy;
        int chCopy;
        synchronized (bufferLock) {
            chunksCopy = new ArrayList<>(recordedChunks);
            framesCopy = totalRecordedFrames;
            chCopy = activeChannels;
        }

        if (framesCopy > 0 && !chunksCopy.isEmpty()) {
            // Render the most recent ~6 seconds of live audio
            int windowFrames = Math.min(framesCopy, activeSampleRate * 6);
            int skipFrames = framesCopy - windowFrames;
            double mid = h / 2.0;
            double amp = (h / 2.0) - 10.0;
            int cols = Math.max(1, (int) w);
            float[] minCol = new float[cols];
            float[] maxCol = new float[cols];

            int globalFrame = 0;
            for (float[] chunk : chunksCopy) {
                int chunkFrames = chunk.length / chCopy;
                if (globalFrame + chunkFrames <= skipFrames) {
                    globalFrame += chunkFrames;
                    continue;
                }
                for (int f = 0; f < chunkFrames; f++) {
                    int gf = globalFrame + f;
                    if (gf < skipFrames) continue;
                    int rel = gf - skipFrames;
                    int col = Math.min(cols - 1, (int) ((rel / (double) Math.max(1, windowFrames)) * cols));
                    float s = chunk[f * chCopy];
                    if (s < minCol[col]) minCol[col] = s;
                    if (s > maxCol[col]) maxCol[col] = s;
                }
                globalFrame += chunkFrames;
            }

            gc.setStroke(paused.get() ? Color.web("#d29922") : Color.web("#f85149"));
            gc.setLineWidth(1.2);
            for (int x = 0; x < cols; x++) {
                double y1 = mid - maxCol[x] * amp;
                double y2 = mid - minCol[x] * amp;
                gc.strokeLine(x, y1, x, Math.max(y1 + 1.0, y2));
            }
        }

        gc.setFill(paused.get() ? Color.web("#d29922") : Color.web("#ff7b72"));
        String badge = paused.get() ? "⏸ PAUSED" : "● REC (.e3audio)";
        gc.fillText(badge + " — " + activeCaptureSource.getLabel()
                + String.format(Locale.US, " | %.2f s", framesCopy / (double) Math.max(1, activeSampleRate)), 10, 18);
    }

    public void close() {
        if (uiRefreshTimer != null) {
            uiRefreshTimer.stop();
        }
        if (recording.get()) {
            stopRecording();
        }
        stopPlayback();
    }

    // --- Audio Format Conversion & Math Helpers (delegated to AudioRecorderUtils) ---

    public static float[] convertSpsStereo44100ToTarget(byte[] pcmBytes, int length, int targetSr, int targetCh) {
        return AudioRecorderUtils.convertSpsStereo44100ToTarget(pcmBytes, length, targetSr, targetCh);
    }

    public static float[] convertPcm16ToTarget(
            byte[] pcmBytes,
            int length,
            int srcSr,
            int srcCh,
            int targetSr,
            int targetCh,
            float gain
    ) {
        return AudioRecorderUtils.convertPcm16ToTarget(pcmBytes, length, srcSr, srcCh, targetSr, targetCh, gain);
    }

    public static AudioRecorderUtils.AudioStats computeStats(SampleData sample) {
        return AudioRecorderUtils.computeStats(sample);
    }

    private static String formatDuration(double seconds) {
        return AudioRecorderUtils.formatDuration(seconds);
    }

    private static String generateDefaultTitle() {
        return "Recording-" + TITLE_TIME_FMT.format(LocalDateTime.now());
    }

    public static String sanitizeFileName(String name) {
        return AudioRecorderUtils.sanitizeFileName(name);
    }

    private static String getRecordIdleStyle() {
        return "-fx-background-color: #cf222e; -fx-text-fill: white; -fx-font-weight: bold; -fx-padding: 6 14;";
    }

    private static String getRecordActiveStyle() {
        return "-fx-background-color: #82071e; -fx-text-fill: white; -fx-font-weight: bold; -fx-padding: 6 14;";
    }

    private static class SpectralAnalysisOutput {
        final SpectralModel model;
        final SpectralSummaryManifest summary;

        SpectralAnalysisOutput(SpectralModel model, SpectralSummaryManifest summary) {
            this.model = model;
            this.summary = summary;
        }
    }
}

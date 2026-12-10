package one.empty3.apps.mylittlesynth;

import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import one.empty3.apps.mylittlesynth.processor.WaveForm;

import javax.sound.midi.*;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Intégration JavaFX de AppNew (grille 12 octaves x 12 notes + sélecteur d'instruments MIDI)
 * dans un nouvel onglet de l'Accordion d'App, connecté à l'enregistrement WAV de SoundProductionSystem.
 */
public class MidiGridPanel extends BorderPane {

    private static final String[] NOTE_NAMES = {
            "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"
    };

    public static class InstrumentEntry {
        private final SimpleIntegerProperty index;
        private final SimpleStringProperty name;
        private final Instrument instrument;

        public InstrumentEntry(int index, Instrument instrument) {
            this.index = new SimpleIntegerProperty(index);
            this.name = new SimpleStringProperty(instrument != null ? instrument.getName() : "Default");
            this.instrument = instrument;
        }

        public int getIndex() {
            return index.get();
        }

        public String getName() {
            return name.get();
        }

        public Instrument getInstrument() {
            return instrument;
        }
    }

    private final App app;
    private Synthesizer synth;
    private Receiver synthRcvr;
    private final int channelIndex = 0;
    private int lastLoadedInstrument = -1;
    private Instrument[] availableInstruments = new Instrument[0];

    private final RadioButton midiModeRb = new RadioButton("MIDI Instruments (GM)");
    private final RadioButton appEngineModeRb = new RadioButton("App Synth / WAV Sampler / Fourier");
    private final Button recordBtn = new Button("Record");
    private final Button recordE3AudioBtn = new Button("Record .e3audio");
    private final Label statusLabel = new Label("Prêt — Sélectionnez un instrument et appuyez sur une touche");

    private final TableView<InstrumentEntry> instrumentTable = new TableView<>();
    private final Set<Integer> activeMidiRecordingNotes = Collections.synchronizedSet(new HashSet<>());
    private volatile boolean running = true;
    private Thread midiRecordMirrorThread;

    public MidiGridPanel(App app) {
        this.app = app;
        initMidiSynthesizer();
        initMidiRecordMirrorThread();
        initUI();
    }

    private void initMidiSynthesizer() {
        try {
            synth = MidiSystem.getSynthesizer();
            synth.open();
            synthRcvr = synth.getReceiver();
            availableInstruments = synth.getAvailableInstruments();
        } catch (MidiUnavailableException e) {
            e.printStackTrace();
            statusLabel.setText("MIDI indisponible — basculez sur App Synth / Sampler");
        }
    }

    /**
     * Lorsque le mode MIDI est actif ET que l'enregistrement WAV est lancé dans App,
     * ce thread génère un flux PCM stéréo 44100 Hz correspondant aux notes tenues
     * et l'envoie vers SoundProductionSystem.writeWaveBuffer(...) afin que le fichier
     * outputWave-...record.wav contienne bien l'audio joué depuis cette grille.
     */
    private void initMidiRecordMirrorThread() {
        midiRecordMirrorThread = new Thread(() -> {
            final int blockFrames = 512;
            final double sampleRate = 44100.0;
            final byte[] pcm = new byte[blockFrames * 4];
            long sampleClock = 0;

            while (running) {
                SoundProductionSystem sps = app.getSoundProductionSystem();
                boolean shouldMirror = midiModeRb.isSelected()
                        && sps != null
                        && sps.isCapturing()
                        && !activeMidiRecordingNotes.isEmpty();

                if (!shouldMirror) {
                    try {
                        Thread.sleep(10);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                    continue;
                }

                Integer[] notes;
                synchronized (activeMidiRecordingNotes) {
                    notes = activeMidiRecordingNotes.toArray(new Integer[0]);
                }
                if (notes.length == 0) {
                    continue;
                }

                double vol = app.getPlayer() != null ? (app.getPlayer().getVolume() / 100.0) : 1.0;
                for (int f = 0; f < blockFrames; f++) {
                    double t = (sampleClock++) / sampleRate;
                    double sum = 0.0;
                    for (int midi : notes) {
                        double freq = 440.0 * Math.pow(2.0, (midi - 69) / 12.0);
                        // Timbre riche (fondamentale + harmoniques 2 & 3)
                        sum += 0.65 * Math.sin(2.0 * Math.PI * freq * t)
                                + 0.25 * Math.sin(4.0 * Math.PI * freq * t)
                                + 0.10 * Math.sin(6.0 * Math.PI * freq * t);
                    }
                    double scaled = (sum / notes.length) * vol * 26000.0;
                    short s = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, (int) scaled));
                    pcm[f * 4] = (byte) (s & 0xff);
                    pcm[f * 4 + 1] = (byte) (s >> 8);
                    pcm[f * 4 + 2] = (byte) (s & 0xff);
                    pcm[f * 4 + 3] = (byte) (s >> 8);
                }
                sps.writeWaveBuffer(pcm, pcm.length);

                try {
                    Thread.sleep(10);
                } catch (InterruptedException ignored) {
                    break;
                }
            }
        }, "AppNew-Midi-WavRecorder-Mirror");
        midiRecordMirrorThread.setDaemon(true);
        midiRecordMirrorThread.start();
    }

    private void initUI() {
        setPadding(new Insets(10));

        // --- Barre supérieure ---
        ToggleGroup modeGroup = new ToggleGroup();
        midiModeRb.setToggleGroup(modeGroup);
        appEngineModeRb.setToggleGroup(modeGroup);
        midiModeRb.setSelected(true);

        recordBtn.setStyle("-fx-font-weight: bold;");
        recordBtn.setOnAction(e -> app.toggleWavRecording());

        recordE3AudioBtn.setStyle("-fx-background-color: #1f883d; -fx-text-fill: white; -fx-font-weight: bold;");
        recordE3AudioBtn.setOnAction(e -> app.toggleE3AudioRecording());

        HBox topBar = new HBox(12,
                new Label("Moteur :"),
                midiModeRb,
                appEngineModeRb,
                new Separator(),
                recordBtn,
                recordE3AudioBtn,
                statusLabel
        );
        topBar.setAlignment(Pos.CENTER_LEFT);
        topBar.setPadding(new Insets(0, 0, 10, 0));
        setTop(topBar);

        // --- Grille 12 octaves x 13 colonnes (remplace KeyContainer) ---
        GridPane keyGrid = new GridPane();
        keyGrid.setHgap(3);
        keyGrid.setVgap(3);
        keyGrid.setPadding(new Insets(6));

        for (int octave = 1; octave <= 12; octave++) {
            for (int col = 0; col < 13; col++) {
                if (col == 12) {
                    Label octLabel = new Label("Oct:" + octave);
                    octLabel.setStyle("-fx-font-weight: bold; -fx-padding: 4 8;");
                    keyGrid.add(octLabel, col, octave - 1);
                } else {
                    final String noteName = NOTE_NAMES[col];
                    final int oct = octave;
                    final boolean isSharp = noteName.contains("#");
                    final String defaultStyle = isSharp
                            ? "-fx-background-color: #24292f; -fx-text-fill: white; -fx-font-size: 11px; -fx-padding: 6 6;"
                            : "-fx-background-color: #ffffff; -fx-text-fill: #1a1a1a; -fx-border-color: #bbbbbb; -fx-font-size: 11px; -fx-padding: 6 6;";
                    final String pressedStyle = "-fx-background-color: #0969da; -fx-text-fill: white; -fx-font-weight: bold; -fx-font-size: 11px; -fx-padding: 6 6;";

                    Button btn = new Button(noteName + ":" + oct);
                    btn.setMinWidth(46);
                    btn.setMaxWidth(Double.MAX_VALUE);
                    btn.setStyle(defaultStyle);

                    final int[] activeMidiRef = new int[]{-1};

                    Runnable pressAction = () -> {
                        if (activeMidiRef[0] >= 0) return;
                        int tone = SoundProductionSystem.equiv(noteName + oct);
                        int midiNote = Math.max(0, Math.min(127, SoundProductionSystem.equivToMidi(tone)));
                        activeMidiRef[0] = midiNote;
                        btn.setStyle(pressedStyle);
                        startKeyNote(tone, midiNote, noteName + oct);
                    };

                    Runnable releaseAction = () -> {
                        if (activeMidiRef[0] >= 0) {
                            int midiNote = activeMidiRef[0];
                            activeMidiRef[0] = -1;
                            btn.setStyle(defaultStyle);
                            stopKeyNote(SoundProductionSystem.midiToEquiv(midiNote), midiNote);
                        }
                    };

                    btn.setOnMousePressed(e -> pressAction.run());
                    btn.setOnMouseReleased(e -> releaseAction.run());
                    btn.setOnMouseExited(e -> releaseAction.run());
                    btn.setOnTouchPressed(e -> pressAction.run());
                    btn.setOnTouchReleased(e -> releaseAction.run());

                    keyGrid.add(btn, col, octave - 1);
                }
            }
        }

        ScrollPane gridScroll = new ScrollPane(keyGrid);
        gridScroll.setFitToWidth(true);

        // --- Table des instruments MIDI (remplace InstrumentChooser) ---
        ObservableList<InstrumentEntry> entries = FXCollections.observableArrayList();
        for (int i = 0; i < availableInstruments.length; i++) {
            entries.add(new InstrumentEntry(i, availableInstruments[i]));
        }

        FilteredList<InstrumentEntry> filtered = new FilteredList<>(entries, p -> true);
        TextField filterField = new TextField();
        filterField.setPromptText("Filtrer les instruments MIDI...");
        filterField.textProperty().addListener((obs, oldV, newV) -> {
            String q = newV == null ? "" : newV.trim().toLowerCase();
            filtered.setPredicate(item -> q.isEmpty() || item.getName().toLowerCase().contains(q));
        });

        TableColumn<InstrumentEntry, Number> idxCol = new TableColumn<>("#");
        idxCol.setCellValueFactory(data -> data.getValue().index);
        idxCol.setPrefWidth(45);

        TableColumn<InstrumentEntry, String> nameCol = new TableColumn<>("Instrument MIDI");
        nameCol.setCellValueFactory(data -> data.getValue().name);
        nameCol.setPrefWidth(220);

        instrumentTable.getColumns().addAll(idxCol, nameCol);
        instrumentTable.setItems(filtered);
        if (!entries.isEmpty()) {
            instrumentTable.getSelectionModel().select(0);
        }
        instrumentTable.getSelectionModel().selectedItemProperty().addListener((obs, o, sel) -> {
            if (sel != null) {
                statusLabel.setText("Instrument : " + sel.getName());
            }
        });

        VBox instrumentBox = new VBox(6, filterField, instrumentTable);
        instrumentBox.setPadding(new Insets(6));
        VBox.setVgrow(instrumentTable, Priority.ALWAYS);

        SplitPane splitPane = new SplitPane(gridScroll, instrumentBox);
        splitPane.setDividerPositions(0.68);
        setCenter(splitPane);
    }

    private void startKeyNote(int tone, int midiNote, String noteLabel) {
        if (midiModeRb.isSelected() && synth != null && synthRcvr != null) {
            InstrumentEntry selected = instrumentTable.getSelectionModel().getSelectedItem();
            int instrIdx = selected != null ? selected.getIndex() : 0;
            try {
                if (instrIdx >= 0 && instrIdx < availableInstruments.length && instrIdx != lastLoadedInstrument) {
                    Instrument instr = availableInstruments[instrIdx];
                    synth.loadInstrument(instr);
                    synth.getChannels()[channelIndex].programChange(instr.getPatch().getProgram());
                    lastLoadedInstrument = instrIdx;
                }
                int velocity = app.getPlayer() != null
                        ? Math.max(1, Math.min(127, (int) (app.getPlayer().getVolume() * 1.27)))
                        : 93;
                ShortMessage onMsg = new ShortMessage();
                onMsg.setMessage(ShortMessage.NOTE_ON, channelIndex, midiNote, velocity);
                synthRcvr.send(onMsg, -1);
                activeMidiRecordingNotes.add(midiNote);
                statusLabel.setText("MIDI Note ON : " + noteLabel + " (MIDI " + midiNote + ")");
            } catch (InvalidMidiDataException e) {
                e.printStackTrace();
            }
        } else {
            // Mode App Synth / WAV Sampler / Fourier Engine (directement relié à Player & SoundProductionSystem)
            app.playExternalNote(tone, midiNote, noteLabel);
            statusLabel.setText("App Engine ON : " + noteLabel + " (MIDI " + midiNote + ")");
        }
    }

    private void stopKeyNote(int tone, int midiNote) {
        activeMidiRecordingNotes.remove(midiNote);
        if (midiModeRb.isSelected() && synthRcvr != null) {
            try {
                ShortMessage offMsg = new ShortMessage();
                offMsg.setMessage(ShortMessage.NOTE_OFF, channelIndex, midiNote, 0);
                synthRcvr.send(offMsg, -1);
            } catch (InvalidMidiDataException e) {
                e.printStackTrace();
            }
        }
        app.stopExternalNote(tone, midiNote);
    }

    public void updateRecordingState(boolean recording, String infoText) {
        if (recording) {
            recordBtn.setText("■ Stop Record");
            recordBtn.setStyle("-fx-background-color: #cf222e; -fx-text-fill: white; -fx-font-weight: bold;");
        } else {
            recordBtn.setText("Record");
            recordBtn.setStyle("-fx-font-weight: bold;");
        }
        if (infoText != null && !infoText.isEmpty()) {
            statusLabel.setText(infoText);
        }
    }

    public void updateE3AudioRecordingState(boolean recording, String infoText) {
        if (recording) {
            recordE3AudioBtn.setText("■ Stop .e3audio");
            recordE3AudioBtn.setStyle("-fx-background-color: #82071e; -fx-text-fill: white; -fx-font-weight: bold;");
        } else {
            recordE3AudioBtn.setText("Record .e3audio");
            recordE3AudioBtn.setStyle("-fx-background-color: #1f883d; -fx-text-fill: white; -fx-font-weight: bold;");
        }
        if (infoText != null && !infoText.isEmpty()) {
            statusLabel.setText(infoText);
        }
    }

    public void close() {
        running = false;
        activeMidiRecordingNotes.clear();
        if (synth != null && synth.isOpen()) {
            synth.close();
        }
    }
}

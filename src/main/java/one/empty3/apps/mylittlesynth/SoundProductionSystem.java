package one.empty3.apps.mylittlesynth;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.AudioFileFormat.Type;

public class SoundProductionSystem {
   public interface PcmTapListener {
      void onPcmBuffer(byte[] data, int length);
   }

   private ByteArrayInputStream audioInputStreamWave;
   private OutputStream newOutWavFile;
   private boolean ended;
   private volatile boolean recording = false;
   private final ByteArrayOutputStream recordedStream = new ByteArrayOutputStream();
   private final CopyOnWriteArrayList<PcmTapListener> pcmTapListeners = new CopyOnWriteArrayList<>();
   private File lastSavedWavFile;
   private File outWavFile;
   private AudioFormat af;
   byte[] buffer;
   AudioInputStream audioInputStream;
   private int buffIdx;
   private final int samplerate;
   private int buffLen;
   private SourceDataLine sdl;
   private final int BUFFMAXLENGTH;
   boolean bigEndian;
   boolean signed;
   int bits;
   int channels;
   double sampleRate;
   long durationInSample = 44100*60*5;

   private static final float[] FREQ_TABLE = new float[256];

   static {
      for (int i = -128; i <= 127; i++) {
         FREQ_TABLE[i + 128] = (float) (440.0D * Math.pow(2.0D, (double) i / 12.0D));
      }
   }

   public static float getFrequency(int tone) {
      if (tone >= -128 && tone <= 127) {
         return FREQ_TABLE[tone + 128];
      }
      return (float) (440.0D * Math.pow(2.0D, (double) tone / 12.0D));
   }

   public SourceDataLine getLine() {
      return this.sdl;
   }

   public OutputStream getNewOutWavFile() {
      this.outWavFile = this.getOutWavFile();

      try {
         return new FileOutputStream(this.outWavFile);
      } catch (FileNotFoundException var2) {
         var2.printStackTrace();
         return null;
      }
   }

   public boolean isEnded() {
      return this.ended;
   }

   public SoundProductionSystem(float secondsFile) {
      this();
      this.outWavFile = this.getOutWavFile();
      this.buffer = new byte[31752000];
      this.af = new AudioFormat((float)this.sampleRate, this.bits, this.channels, this.signed, this.bigEndian);
   }

   public File getOutWavFile() {
      return new File("outputWave-" + System.nanoTime() + "record.wav");
   }

   public synchronized void startRecording() {
      this.recordedStream.reset();
      this.outWavFile = this.getOutWavFile();
      this.recording = true;
      System.out.println("WAV Recording started -> " + this.outWavFile.getName());
   }

   public boolean isRecording() {
      return this.recording;
   }

   public void addPcmTapListener(PcmTapListener listener) {
      if (listener != null && !this.pcmTapListeners.contains(listener)) {
         this.pcmTapListeners.add(listener);
      }
   }

   public void removePcmTapListener(PcmTapListener listener) {
      if (listener != null) {
         this.pcmTapListeners.remove(listener);
      }
   }

   public boolean isCapturing() {
      return this.recording || !this.pcmTapListeners.isEmpty();
   }

   public File getLastSavedWavFile() {
      return this.lastSavedWavFile;
   }

   public synchronized File stopRecordingAndWrite() {
      this.recording = false;
      return this.write();
   }

   public void writeWaveBuffer(byte[] data) {
      if (data == null || data.length == 0) {
         return;
      }
      writeWaveBuffer(data, data.length);
   }

   public void writeWaveBuffer(byte[] data, int length) {
      if (data == null || length <= 0) {
         return;
      }
      int safeLen = Math.min(length, data.length);
      if (!this.pcmTapListeners.isEmpty()) {
         for (PcmTapListener listener : this.pcmTapListeners) {
            try {
               listener.onPcmBuffer(data, safeLen);
            } catch (Exception ignored) {
            }
         }
      }
      synchronized (this) {
         if (!this.recording) {
            return;
         }
         this.recordedStream.write(data, 0, safeLen);
         this.buffLen = this.recordedStream.size();
         if (this.buffLen >= this.BUFFMAXLENGTH || this.isEnded()) {
            this.write();
         }
      }
   }

   public synchronized File write() {
      byte[] recordedBytes = this.recordedStream.toByteArray();
      if (recordedBytes.length == 0) {
         return null;
      }
      File target = this.outWavFile != null ? this.outWavFile : this.getOutWavFile();
      try (ByteArrayInputStream bais = new ByteArrayInputStream(recordedBytes);
           AudioInputStream ais = new AudioInputStream(bais, this.af, recordedBytes.length / 4L)) {
         this.audioInputStream = ais;
         AudioSystem.write(ais, Type.WAVE, target);
         this.lastSavedWavFile = target;
         System.out.println("Saved WAV recording: " + target.getAbsolutePath() + " (" + recordedBytes.length + " bytes)");
      } catch (IOException var3) {
         var3.printStackTrace();
         return null;
      }

      this.recordedStream.reset();
      this.buffLen = 0;
      this.outWavFile = this.getOutWavFile();
      return target;
   }

   public SoundProductionSystem() {
      this.buffIdx = 0;
      this.samplerate = 44100;
      this.buffLen = 400;
      this.BUFFMAXLENGTH = 31752000;
      this.bigEndian = false;
      this.signed = true;
      this.bits = 16;
      this.channels = 2;
      this.sampleRate = 44100.0D;
      this.af = new AudioFormat(44100.0F, 16, 2, true, false);

      try {
         this.sdl = AudioSystem.getSourceDataLine(this.af);
      } catch (LineUnavailableException var3) {
         var3.printStackTrace();
      }

      try {
         this.sdl.open();
      } catch (LineUnavailableException var2) {
         var2.printStackTrace();
      }

      this.sdl.start();
   }

   public float calculateNoteFrequency(float halfTone) {
      int roundTone = Math.round(halfTone);
      if (Math.abs(halfTone - (float) roundTone) < 1e-4f && roundTone >= -128 && roundTone <= 127) {
         return FREQ_TABLE[roundTone + 128];
      }
      return (float) (440.0D * Math.pow(2.0D, 0.08333333333333333D * (double) halfTone));
   }

   public void end() {
      if (this.sdl != null) {
         try {
            this.sdl.drain();
            this.sdl.stop();
            this.sdl.close();
         } catch (Exception e) {
            e.printStackTrace();
         }
      }

      if (this.audioInputStream != null) {
         try {
            this.audioInputStream.close();
         } catch (IOException var2) {
            var2.printStackTrace();
         }
      }
   }

   public static int equiv(String noteAnglaise) {
      if (noteAnglaise == null || noteAnglaise.isEmpty()) {
         return 0;
      }

      int tone = 0;
      noteAnglaise = noteAnglaise.toUpperCase();
      switch(noteAnglaise.charAt(0)) {
      case 'A':
         tone += 0;
         break;
      case 'B':
         tone += 2;
         break;
      case 'C':
         tone -= 9;
         break;
      case 'D':
         tone -= 7;
         break;
      case 'E':
         tone -= 5;
         break;
      case 'F':
         tone -= 4;
         break;
      case 'G':
         tone -= 2;
         break;
      }
      int half = 0;

      String toneStr = "";
      if (noteAnglaise.length() > 1) {
         if (Character.isDigit(noteAnglaise.charAt(1))) {
            toneStr = toneStr + noteAnglaise.charAt(1);
         } else if (noteAnglaise.charAt(1) == '#') {
            half = 1;
         } else if (noteAnglaise.charAt(1) == 'B' || noteAnglaise.charAt(1) == 'b') {
            half = -1;
         }
      }

      if (noteAnglaise.length() > 2 && Character.isDigit(noteAnglaise.charAt(2))) {
         toneStr = toneStr + noteAnglaise.charAt(2);
      }

      if (half == 0 && noteAnglaise.length() > 2) {
         char lastChar = noteAnglaise.charAt(noteAnglaise.length() - 1);
         if (lastChar == '#') {
            half = 1;
         } else if (lastChar == 'B' || lastChar == 'b') {
            half = -1;
         }
      }

      int oct = toneStr.isEmpty() ? 0 : Integer.parseInt(toneStr);
      tone += oct * 12 - 4 + half;
      return tone;
   }

   public static int equivToMidi(int tone) {
      return tone + 25;
   }

   public static int midiToEquiv(int midiNote) {
      return midiNote - 25;
   }

   public static int noteToMidi(String noteAnglaise) {
      if (noteAnglaise == null || noteAnglaise.isEmpty()) {
         return 60;
      }
      return equivToMidi(equiv(noteAnglaise));
   }

   public static String midiToNoteName(int midiNote) {
      String[] en = {"C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"};
      String[] fr = {"do", "do#", "re", "re#", "mi", "fa", "fa#", "sol", "sol#", "la", "la#", "si"};
      int semitone = Math.floorMod(midiNote, 12);
      int octave = (midiNote / 12) - 1;
      return en[semitone] + octave + " (" + fr[semitone] + " " + octave + ")";
   }

   public byte[] getBuffer() {
      return this.buffer;
   }

   public void setEnded(boolean ended) {
      this.ended = ended;
   }
}

package one.empty3.apps.mylittlesynth

import one.empty3.audio.sampler.core.SampleData
import one.empty3.audio.sampler.core.WavReader
import one.empty3.audio.sampler.core.WavWriter
import one.empty3.audio.sampler.io.AdsrManifest
import one.empty3.audio.sampler.io.AudioMarkerManifest
import one.empty3.audio.sampler.io.E3AudioData
import one.empty3.audio.sampler.io.E3AudioLoader
import one.empty3.audio.sampler.io.E3AudioManifest
import one.empty3.audio.sampler.io.E3AudioWriter
import one.empty3.audio.sampler.io.LoopManifest
import one.empty3.audio.sampler.io.SpectralSummaryManifest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class E3AudioTest {

    private fun createSineSample(sampleRate: Int, frames: Int, channels: Int, freqHz: Double, rootMidi: Int = 60): SampleData {
        val samples = FloatArray(frames * channels)
        for (f in 0 until frames) {
            val v = (0.6 * sin(2.0 * PI * freqHz * f / sampleRate)).toFloat()
            for (ch in 0 until channels) {
                samples[f * channels + ch] = v
            }
        }
        return SampleData(samples, sampleRate, channels, rootMidi)
    }

    @Test
    fun testWavWriterAndReaderRoundTrip() {
        val original = createSineSample(44100, 2048, 2, 440.0, rootMidi = 69)
        val wav16 = WavWriter.encode(original, 16)
        val decoded16 = WavReader.decode(wav16, 69)

        assertEquals(44100, decoded16.sampleRate)
        assertEquals(2, decoded16.channels)
        assertEquals(2048, decoded16.frameCount)
        assertEquals(69, decoded16.rootMidi)
        for (i in original.samples.indices) {
            assertEquals(original.samples[i], decoded16.samples[i], 1e-4f)
        }

        val wav32 = WavWriter.encode(original, 32)
        val decoded32 = WavReader.decode(wav32, 69)
        for (i in original.samples.indices) {
            assertEquals(original.samples[i], decoded32.samples[i], 1e-6f)
        }
    }

    @Test
    fun testE3AudioArchiveWriteAndLoadRoundTrip() {
        val sample = createSineSample(48000, 4800, 2, 261.63, rootMidi = 60)
        val markers = listOf(
            AudioMarkerManifest("Intro", 0, 0.0),
            AudioMarkerManifest("Peak", 2400, 0.05)
        )
        val loop = LoopManifest(enabled = true, startFrame = 100, endFrame = 4000)
        val adsr = AdsrManifest(attack = 0.02f, decay = 0.2f, sustain = 0.7f, release = 0.35f)
        val spectral = SpectralSummaryManifest(dominantFrequencyHz = 261.63, peakAmplitude = 0.6f, rmsDb = -7.5, fftWindowSize = 2048)

        val baos = ByteArrayOutputStream()
        E3AudioWriter.write(
            output = baos,
            title = "SynthTake1",
            sampleData = sample,
            author = "Manuel",
            source = "MIX",
            gain = 1.2f,
            markers = markers,
            loop = loop,
            adsr = adsr,
            spectralSummary = spectral
        )

        val archiveBytes = baos.toByteArray()
        val entryNames = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(archiveBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entryNames.add(entry.name)
                zis.closeEntry()
            }
        }
        assertTrue(entryNames.contains("audio.json"))
        assertTrue(entryNames.contains("audio/recording.wav"))

        val loaded = E3AudioLoader.load(ByteArrayInputStream(archiveBytes))
        assertEquals("e3audio", loaded.manifest.format)
        assertEquals(1, loaded.manifest.version)
        assertEquals("SynthTake1", loaded.manifest.title)
        assertEquals("Manuel", loaded.manifest.author)
        assertEquals("MIX", loaded.manifest.source)
        assertEquals(48000, loaded.manifest.sampleRate)
        assertEquals(2, loaded.manifest.channels)
        assertEquals(4800, loaded.manifest.frameCount)
        assertEquals(60, loaded.manifest.rootMidi)
        assertEquals(1.2f, loaded.manifest.gain, 1e-5f)
        assertEquals(2, loaded.manifest.markers.size)
        assertEquals("Peak", loaded.manifest.markers[1].label)
        assertNotNull(loaded.manifest.loop)
        assertTrue(loaded.manifest.loop!!.enabled)
        assertEquals(261.63, loaded.manifest.spectralSummary!!.dominantFrequencyHz, 0.01)

        assertEquals(sample.frameCount, loaded.sampleData.frameCount)
        assertEquals(sample.sampleRate, loaded.sampleData.sampleRate)
        assertEquals(sample.channels, loaded.sampleData.channels)
        for (i in sample.samples.indices) {
            assertEquals(sample.samples[i], loaded.sampleData.samples[i], 1e-4f)
        }
    }

    @Test
    fun testE3AudioFileWriteAndLoad() {
        val tempFile = File.createTempFile("test-recording-", ".e3audio")
        try {
            val sample = createSineSample(44100, 1024, 1, 440.0, rootMidi = 69)
            val manifest = E3AudioManifest(
                title = "MicTake",
                author = "Tester",
                source = "MICROPHONE",
                rootMidi = 69
            )
            E3AudioWriter.write(tempFile, E3AudioData(manifest, sample))
            assertTrue(tempFile.exists() && tempFile.length() > 100)

            val loaded = E3AudioLoader.load(tempFile)
            assertEquals("MicTake", loaded.manifest.title)
            assertEquals("MICROPHONE", loaded.manifest.source)
            assertEquals(1, loaded.sampleData.channels)
            assertEquals(1024, loaded.sampleData.frameCount)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testE3AudioLoaderRejectsPathTraversal() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            zip.putNextEntry(ZipEntry("../evil.wav"))
            zip.write(byteArrayOf(1, 2, 3))
            zip.closeEntry()
        }
        assertThrows(IllegalArgumentException::class.java) {
            E3AudioLoader.load(ByteArrayInputStream(baos.toByteArray()))
        }
    }

    @Test
    fun testAudioRecorderPcmConversionAndStats() {
        // 4 frames of stereo 16-bit PCM (0.5 amplitude)
        val frames = 4
        val pcm = ByteArray(frames * 4)
        val sVal = (0.5f * 32767f).toInt().toShort()
        for (f in 0 until frames) {
            pcm[f * 4] = (sVal.toInt() and 0xff).toByte()
            pcm[f * 4 + 1] = ((sVal.toInt() shr 8) and 0xff).toByte()
            pcm[f * 4 + 2] = (sVal.toInt() and 0xff).toByte()
            pcm[f * 4 + 3] = ((sVal.toInt() shr 8) and 0xff).toByte()
        }

        val monoDownmix = AudioRecorderUtils.convertPcm16ToTarget(pcm, pcm.size, 44100, 2, 44100, 1, 1.0f)
        assertEquals(frames, monoDownmix.size)
        assertEquals(0.5f, monoDownmix[0], 1e-3f)

        val resampled = AudioRecorderUtils.convertPcm16ToTarget(pcm, pcm.size, 44100, 2, 22050, 2, 1.0f)
        assertTrue(resampled.size in 2..6)

        val stats = AudioRecorderUtils.computeStats(SampleData(monoDownmix, 44100, 1, 60))
        assertEquals(0.5f, stats.peak, 1e-3f)
        assertTrue(abs(stats.rmsDb - (-6.02)) < 0.2)
    }
}

package one.empty3.audio.sampler.io

import kotlinx.serialization.Serializable
import one.empty3.audio.sampler.core.SampleData

@Serializable
data class E3AudioManifest(
    val format: String = "e3audio",
    val version: Int = 1,
    val title: String,
    val author: String = "",
    val createdAt: String = "",
    val source: String = "MICROPHONE",
    val sampleRate: Int = 44100,
    val channels: Int = 2,
    val bitsPerSample: Int = 16,
    val frameCount: Int = 0,
    val durationSeconds: Double = 0.0,
    val rootMidi: Int = 60,
    val gain: Float = 1.0f,
    val audioFile: String = "audio/recording.wav",
    val markers: List<AudioMarkerManifest> = emptyList(),
    val loop: LoopManifest? = null,
    val adsr: AdsrManifest? = null,
    val spectralSummary: SpectralSummaryManifest? = null
)

@Serializable
data class AudioMarkerManifest(
    val label: String,
    val frame: Int,
    val timeSeconds: Double
)

@Serializable
data class AdsrManifest(
    val attack: Float = 0.01f,
    val decay: Float = 0.15f,
    val sustain: Float = 0.8f,
    val release: Float = 0.3f
)

@Serializable
data class SpectralSummaryManifest(
    val dominantFrequencyHz: Double = 0.0,
    val peakAmplitude: Float = 0f,
    val rmsDb: Double = -120.0,
    val fftWindowSize: Int = 2048
)

data class E3AudioData(
    val manifest: E3AudioManifest,
    val sampleData: SampleData
)

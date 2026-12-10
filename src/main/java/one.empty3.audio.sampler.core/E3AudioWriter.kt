package one.empty3.audio.sampler.io

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import one.empty3.audio.sampler.core.SampleData
import one.empty3.audio.sampler.core.WavWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object E3AudioWriter {

    private val json = Json {
        prettyPrint = true
    }

    @JvmStatic
    @JvmOverloads
    fun write(
        output: OutputStream,
        data: E3AudioData,
        bitsPerSample: Int = data.manifest.bitsPerSample
    ) {
        val manifest = data.manifest
        val sampleData = data.sampleData

        require(manifest.format == "e3audio") { "Invalid format: ${manifest.format}" }
        require(manifest.version == 1) { "Unsupported version: ${manifest.version}" }
        require(manifest.title.isNotBlank()) { "Title must not be blank" }
        require(sampleData.frameCount > 0) { "SampleData must contain at least 1 frame" }
        require(bitsPerSample == 16 || bitsPerSample == 32) { "bitsPerSample must be 16 or 32" }

        val path = manifest.audioFile
        require(
            path.startsWith("audio/") &&
                !path.contains("..") &&
                !path.startsWith("/") &&
                '\\' !in path &&
                !path.contains(':')
        ) {
            "Invalid audioFile archive path: $path"
        }

        val normalizedManifest = manifest.copy(
            sampleRate = sampleData.sampleRate,
            channels = sampleData.channels,
            bitsPerSample = bitsPerSample,
            frameCount = sampleData.frameCount,
            durationSeconds = sampleData.frameCount.toDouble() / sampleData.sampleRate.toDouble(),
            rootMidi = sampleData.rootMidi.coerceIn(0, 127),
            createdAt = manifest.createdAt.ifBlank { Instant.now().toString() }
        )

        val manifestText = json.encodeToString(normalizedManifest)
        val wavBytes = WavWriter.encode(sampleData, bitsPerSample)

        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("audio.json"))
            zip.write(manifestText.encodeToByteArray())
            zip.closeEntry()

            zip.putNextEntry(ZipEntry(path))
            zip.write(wavBytes)
            zip.closeEntry()
        }
    }

    @JvmStatic
    @JvmOverloads
    fun write(
        file: File,
        data: E3AudioData,
        bitsPerSample: Int = data.manifest.bitsPerSample
    ) {
        file.parentFile?.let { parent ->
            if (!parent.exists()) {
                parent.mkdirs()
            }
        }
        FileOutputStream(file).use { fos ->
            write(fos, data, bitsPerSample)
        }
    }

    @JvmStatic
    @JvmOverloads
    fun write(
        output: OutputStream,
        title: String,
        sampleData: SampleData,
        author: String = "Empty3",
        source: String = "MICROPHONE",
        gain: Float = 1.0f,
        markers: List<AudioMarkerManifest> = emptyList(),
        loop: LoopManifest? = null,
        adsr: AdsrManifest? = null,
        spectralSummary: SpectralSummaryManifest? = null,
        bitsPerSample: Int = 16
    ) {
        val manifest = E3AudioManifest(
            title = title,
            author = author,
            createdAt = Instant.now().toString(),
            source = source,
            sampleRate = sampleData.sampleRate,
            channels = sampleData.channels,
            bitsPerSample = bitsPerSample,
            frameCount = sampleData.frameCount,
            durationSeconds = sampleData.frameCount.toDouble() / sampleData.sampleRate.toDouble(),
            rootMidi = sampleData.rootMidi.coerceIn(0, 127),
            gain = gain,
            markers = markers,
            loop = loop,
            adsr = adsr,
            spectralSummary = spectralSummary
        )
        write(output, E3AudioData(manifest, sampleData), bitsPerSample)
    }

    @JvmStatic
    @JvmOverloads
    fun write(
        file: File,
        title: String,
        sampleData: SampleData,
        author: String = "Empty3",
        source: String = "MICROPHONE",
        gain: Float = 1.0f,
        markers: List<AudioMarkerManifest> = emptyList(),
        loop: LoopManifest? = null,
        adsr: AdsrManifest? = null,
        spectralSummary: SpectralSummaryManifest? = null,
        bitsPerSample: Int = 16
    ) {
        file.parentFile?.let { parent ->
            if (!parent.exists()) {
                parent.mkdirs()
            }
        }
        FileOutputStream(file).use { fos ->
            write(
                output = fos,
                title = title,
                sampleData = sampleData,
                author = author,
                source = source,
                gain = gain,
                markers = markers,
                loop = loop,
                adsr = adsr,
                spectralSummary = spectralSummary,
                bitsPerSample = bitsPerSample
            )
        }
    }
}

package one.empty3.audio.sampler.io

import kotlinx.serialization.json.Json
import one.empty3.audio.sampler.core.WavReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

object E3AudioLoader {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    @JvmStatic
    fun load(file: File): E3AudioData {
        return FileInputStream(file).use { fis ->
            load(fis)
        }
    }

    @JvmStatic
    fun load(input: InputStream): E3AudioData {
        val files = HashMap<String, ByteArray>()

        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break

                if (!entry.isDirectory) {
                    val name = entry.name
                    validatePath(name)

                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0L

                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue

                        total += count
                        require(total <= MAX_ENTRY_SIZE) {
                            "Entry too large: $name"
                        }
                        output.write(buffer, 0, count)
                    }

                    require(files.put(name, output.toByteArray()) == null) {
                        "Duplicate archive entry: $name"
                    }
                }

                zip.closeEntry()
            }
        }

        val manifestBytes = files["audio.json"]
            ?: error("Missing audio.json in .e3audio archive")

        val manifest = json.decodeFromString(
            E3AudioManifest.serializer(),
            manifestBytes.decodeToString()
        )

        require(manifest.format == "e3audio") { "Unsupported format: ${manifest.format}" }
        require(manifest.version == 1) { "Unsupported version: ${manifest.version}" }
        require(manifest.title.isNotBlank()) { "Audio title must not be blank" }
        validatePath(manifest.audioFile)

        val wavBytes = files[manifest.audioFile]
            ?: error("Missing audio payload: ${manifest.audioFile}")

        val sampleData = WavReader.decode(
            bytes = wavBytes,
            rootMidi = manifest.rootMidi.coerceIn(0, 127)
        )

        return E3AudioData(
            manifest = manifest,
            sampleData = sampleData
        )
    }

    private fun validatePath(path: String) {
        require(path.isNotBlank())
        require('\\' !in path)
        require(!path.startsWith("/"))
        require(!path.contains(':'))

        val segments = path.split('/')
        require(segments.none { it == ".." || it == "." || it.isEmpty() }) {
            "Invalid archive path: $path"
        }
    }

    private const val MAX_ENTRY_SIZE = 256L * 1024 * 1024
}

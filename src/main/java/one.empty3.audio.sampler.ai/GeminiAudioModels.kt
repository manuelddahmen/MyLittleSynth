package one.empty3.audio.sampler.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import one.empty3.audio.sampler.core.SampleData
import one.empty3.audio.sampler.core.WavReader
import one.empty3.audio.sampler.io.AudioMarkerManifest
import java.util.Base64
import kotlin.math.roundToInt

data class GeminiAudioGenerationResult(
    val sampleData: SampleData,
    val rawMimeType: String,
    val model: String,
    val voiceName: String
)

data class GeminiAudioAnalysisResult(
    val summary: String,
    val timbreDescription: String,
    val detectedInstrument: String,
    val estimatedRootMidi: Int,
    val estimatedNoteName: String,
    val suggestedTitle: String,
    val suggestedMarkers: List<AudioMarkerManifest>,
    val suggestedSpectralTiltDb: Double,
    val suggestedFormantShift: Double,
    val rawResponseText: String
)

object GeminiAudioHelper {

    @JvmField
    val STUDIO_VOICES: List<String> = listOf(
        "Kore", "Puck", "Aoede", "Charon", "Fenrir", "Orus", "Zephyr", "Leda",
        "Achernar", "Achird", "Algenib", "Algieba", "Alnilam", "Autonoe",
        "Callirrhoe", "Despina", "Enceladus", "Erinome", "Gacrux", "Iapetus",
        "Laomedeia", "Pulcherrima", "Rasalgethi", "Sadachbia", "Sadaltager",
        "Schedar", "Sulafat", "Umbriel", "Vindemiatrix", "Zubenelgenubi"
    )

    @JvmField
    val TTS_MODELS: List<String> = listOf(
        "gemini-2.5-flash-preview-tts",
        "gemini-2.5-pro-preview-tts",
        "gemini-3.8-flash-tts",
        "gemini-3.8-flash-lite-tts",
        "gemini-3.1-flash-tts-preview"
    )

    @JvmField
    val ANALYSIS_MODELS: List<String> = listOf(
        "gemini-3.5-flash-lite",
        "gemini-2.5-flash",
        "gemini-4-hydrogen"
    )

    @JvmField
    val LIVE_MODELS: List<String> = listOf(
        "models/gemini-2.5-flash-native-audio-preview-12-2025",
        "models/gemini-live-2.5-flash-preview",
        "models/gemini-4-live"
    )

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @JvmStatic
    fun resolveApiKey(explicitKey: String?): String {
        val trimmed = explicitKey?.trim().orEmpty()
        if (trimmed.isNotEmpty()) return trimmed
        val envGemini = System.getenv("GEMINI_API_KEY")?.trim().orEmpty()
        if (envGemini.isNotEmpty()) return envGemini
        val envGoogle = System.getenv("GOOGLE_API_KEY")?.trim().orEmpty()
        if (envGoogle.isNotEmpty()) return envGoogle
        return ""
    }

    @JvmStatic
    @JvmOverloads
    fun parsePcmRateFromMimeType(mimeType: String?, defaultRate: Int = 24000): Int {
        if (mimeType.isNullOrBlank()) return defaultRate
        val match = Regex("""rate\s*=\s*(\d+)""", RegexOption.IGNORE_CASE).find(mimeType)
        val parsed = match?.groupValues?.getOrNull(1)?.toIntOrNull()
        return if (parsed != null && parsed in 8000..192000) parsed else defaultRate
    }

    @JvmStatic
    @JvmOverloads
    fun decodeAudioBytesToSampleData(
        rawBytes: ByteArray,
        mimeType: String?,
        targetSampleRate: Int = 44100,
        targetChannels: Int = 2,
        rootMidi: Int = 60
    ): SampleData {
        require(rawBytes.isNotEmpty()) { "Audio payload is empty" }
        require(targetChannels == 1 || targetChannels == 2) { "targetChannels must be 1 or 2" }

        val looksLikeWav = (mimeType?.contains("wav", ignoreCase = true) == true) ||
            (rawBytes.size >= 12 &&
                rawBytes[0] == 'R'.code.toByte() &&
                rawBytes[1] == 'I'.code.toByte() &&
                rawBytes[2] == 'F'.code.toByte() &&
                rawBytes[3] == 'F'.code.toByte())

        val decoded = if (looksLikeWav) {
            WavReader.decode(rawBytes, rootMidi)
        } else {
            val srcRate = parsePcmRateFromMimeType(mimeType, 24000)
            decodePcm16Mono(rawBytes, srcRate, rootMidi)
        }

        return convertSampleData(decoded, targetSampleRate, targetChannels, rootMidi)
    }

    @JvmStatic
    @JvmOverloads
    fun decodeBase64AudioToSampleData(
        base64Data: String,
        mimeType: String?,
        targetSampleRate: Int = 44100,
        targetChannels: Int = 2,
        rootMidi: Int = 60
    ): SampleData {
        val rawBytes = Base64.getDecoder().decode(base64Data.trim())
        return decodeAudioBytesToSampleData(rawBytes, mimeType, targetSampleRate, targetChannels, rootMidi)
    }

    @JvmStatic
    fun decodePcm16Mono(pcmBytes: ByteArray, sampleRate: Int, rootMidi: Int = 60): SampleData {
        val frameCount = pcmBytes.size / 2
        val floats = FloatArray(frameCount)
        for (i in 0 until frameCount) {
            val lo = pcmBytes[i * 2].toInt() and 0xff
            val hi = pcmBytes[i * 2 + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort()
            floats[i] = (sample / 32768f).coerceIn(-1f, 1f)
        }
        return SampleData(floats, sampleRate, 1, rootMidi.coerceIn(0, 127))
    }

    @JvmStatic
    fun convertSampleData(
        source: SampleData,
        targetSampleRate: Int,
        targetChannels: Int,
        rootMidi: Int = source.rootMidi
    ): SampleData {
        val chAdjusted = if (source.channels == targetChannels) {
            source.samples
        } else if (source.channels == 1 && targetChannels == 2) {
            FloatArray(source.frameCount * 2).also { out ->
                for (f in 0 until source.frameCount) {
                    val v = source.samples[f]
                    out[f * 2] = v
                    out[f * 2 + 1] = v
                }
            }
        } else {
            FloatArray(source.frameCount).also { out ->
                for (f in 0 until source.frameCount) {
                    out[f] = 0.5f * (source.samples[f * 2] + source.samples[f * 2 + 1])
                }
            }
        }

        val resampled = if (source.sampleRate == targetSampleRate) {
            chAdjusted
        } else {
            resampleInterleaved(chAdjusted, source.sampleRate, targetSampleRate, targetChannels)
        }

        return SampleData(resampled, targetSampleRate, targetChannels, rootMidi.coerceIn(0, 127))
    }

    @JvmStatic
    fun resampleInterleaved(input: FloatArray, srcSr: Int, targetSr: Int, channels: Int): FloatArray {
        val srcFrames = input.size / channels
        if (srcFrames <= 0 || srcSr <= 0 || targetSr <= 0 || srcSr == targetSr) return input
        val dstFrames = maxOf(1, (srcFrames * (targetSr.toDouble() / srcSr.toDouble())).roundToInt())
        val out = FloatArray(dstFrames * channels)
        val ratio = srcSr.toDouble() / targetSr.toDouble()
        for (df in 0 until dstFrames) {
            val srcPos = df * ratio
            val idx0 = srcPos.toInt().coerceIn(0, srcFrames - 1)
            val idx1 = (idx0 + 1).coerceAtMost(srcFrames - 1)
            val frac = (srcPos - idx0).toFloat()
            for (ch in 0 until channels) {
                val s0 = input[idx0 * channels + ch]
                val s1 = input[idx1 * channels + ch]
                out[df * channels + ch] = (s0 + (s1 - s0) * frac).coerceIn(-1f, 1f)
            }
        }
        return out
    }

    @JvmStatic
    fun downsampleToMono16kPcm16(sampleData: SampleData): ByteArray {
        val converted = convertSampleData(sampleData, targetSampleRate = 16000, targetChannels = 1)
        val out = ByteArray(converted.frameCount * 2)
        for (f in 0 until converted.frameCount) {
            val s = (converted.samples[f].coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767)
            out[f * 2] = (s and 0xff).toByte()
            out[f * 2 + 1] = ((s shr 8) and 0xff).toByte()
        }
        return out
    }

    @JvmStatic
    @JvmOverloads
    fun buildTtsRequestJson(
        prompt: String,
        voiceName: String = "Kore",
        styleInstruction: String? = null
    ): String {
        val fullText = if (!styleInstruction.isNullOrBlank()) {
            "Style: ${styleInstruction.trim()}\n${prompt.trim()}"
        } else {
            prompt.trim()
        }

        val payload = buildJsonObject {
            putJsonArray("contents") {
                add(buildJsonObject {
                    putJsonArray("parts") {
                        add(buildJsonObject {
                            put("text", fullText)
                        })
                    }
                })
            }
            putJsonObject("generationConfig") {
                putJsonArray("responseModalities") {
                    add(JsonPrimitive("AUDIO"))
                }
                putJsonObject("speechConfig") {
                    putJsonObject("voiceConfig") {
                        putJsonObject("prebuiltVoiceConfig") {
                            put("voiceName", voiceName.ifBlank { "Kore" })
                        }
                    }
                }
            }
        }
        return payload.toString()
    }

    @JvmStatic
    fun buildAudioAnalysisRequestJson(prompt: String, wavBytes: ByteArray): String {
        val base64Wav = Base64.getEncoder().encodeToString(wavBytes)
        val payload = buildJsonObject {
            putJsonArray("contents") {
                add(buildJsonObject {
                    putJsonArray("parts") {
                        add(buildJsonObject {
                            put("text", prompt)
                        })
                        add(buildJsonObject {
                            putJsonObject("inlineData") {
                                put("mimeType", "audio/wav")
                                put("data", base64Wav)
                            }
                        })
                    }
                })
            }
        }
        return payload.toString()
    }

    @JvmStatic
    fun parseGenerateContentAudioResponse(
        jsonText: String,
        model: String,
        voiceName: String,
        targetSampleRate: Int = 44100,
        targetChannels: Int = 2,
        rootMidi: Int = 60
    ): GeminiAudioGenerationResult {
        val root = json.parseToJsonElement(jsonText).jsonObject
        root["error"]?.jsonObject?.let { err ->
            val msg = err["message"]?.jsonPrimitive?.contentOrNull ?: err.toString()
            error("Gemini API error: $msg")
        }

        val candidates = root["candidates"]?.jsonArray
            ?: error("No candidates returned by Gemini API")

        for (cand in candidates) {
            val parts = cand.jsonObject["content"]?.jsonObject?.get("parts")?.jsonArray ?: continue
            for (part in parts) {
                val inlineData = part.jsonObject["inlineData"]?.jsonObject
                    ?: part.jsonObject["inline_data"]?.jsonObject
                    ?: continue
                val dataB64 = inlineData["data"]?.jsonPrimitive?.contentOrNull ?: continue
                val mimeType = inlineData["mimeType"]?.jsonPrimitive?.contentOrNull
                    ?: inlineData["mime_type"]?.jsonPrimitive?.contentOrNull
                    ?: "audio/L16;codec=pcm;rate=24000"
                val sampleData = decodeBase64AudioToSampleData(
                    base64Data = dataB64,
                    mimeType = mimeType,
                    targetSampleRate = targetSampleRate,
                    targetChannels = targetChannels,
                    rootMidi = rootMidi
                )
                return GeminiAudioGenerationResult(
                    sampleData = sampleData,
                    rawMimeType = mimeType,
                    model = model,
                    voiceName = voiceName
                )
            }
        }

        val textFallback = extractCandidateText(root)
        error(
            if (textFallback.isNotBlank()) {
                "Gemini returned text instead of audio: $textFallback"
            } else {
                "Gemini response contained no audio inlineData"
            }
        )
    }

    @JvmStatic
    fun parseGenerateContentTextResponse(jsonText: String): String {
        val root = json.parseToJsonElement(jsonText).jsonObject
        root["error"]?.jsonObject?.let { err ->
            val msg = err["message"]?.jsonPrimitive?.contentOrNull ?: err.toString()
            error("Gemini API error: $msg")
        }
        return extractCandidateText(root)
    }

    private fun extractCandidateText(root: JsonObject): String {
        val candidates = root["candidates"]?.jsonArray ?: return ""
        val sb = StringBuilder()
        for (cand in candidates) {
            val parts = cand.jsonObject["content"]?.jsonObject?.get("parts")?.jsonArray ?: continue
            for (part in parts) {
                val text = part.jsonObject["text"]?.jsonPrimitive?.contentOrNull
                if (!text.isNullOrBlank()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(text)
                }
            }
        }
        return sb.toString().trim()
    }

    @JvmStatic
    fun parseAnalysisResult(responseText: String, sampleRate: Int = 44100): GeminiAudioAnalysisResult {
        val jsonBlock = extractFirstJsonObject(responseText)
        if (jsonBlock != null) {
            try {
                val obj = json.parseToJsonElement(jsonBlock).jsonObject
                val summary = obj["summary"]?.jsonPrimitive?.contentOrNull ?: responseText
                val timbre = obj["timbreDescription"]?.jsonPrimitive?.contentOrNull ?: ""
                val instrument = obj["detectedInstrument"]?.jsonPrimitive?.contentOrNull ?: "Unknown"
                val rootMidi = (obj["estimatedRootMidi"]?.jsonPrimitive?.intOrNull ?: 60).coerceIn(0, 127)
                val noteName = obj["estimatedNoteName"]?.jsonPrimitive?.contentOrNull ?: "C4"
                val title = obj["suggestedTitle"]?.jsonPrimitive?.contentOrNull ?: "AI-Analyzed-Take"
                val tilt = (obj["suggestedSpectralTiltDb"]?.jsonPrimitive?.doubleOrNull ?: 0.0).coerceIn(-12.0, 12.0)
                val formant = (obj["suggestedFormantShift"]?.jsonPrimitive?.doubleOrNull ?: 1.0).coerceIn(0.5, 2.0)

                val markers = ArrayList<AudioMarkerManifest>()
                val markerArr: JsonArray? = obj["suggestedMarkers"]?.jsonArray
                if (markerArr != null) {
                    for (m in markerArr) {
                        val mObj = m.jsonObject
                        val label = mObj["label"]?.jsonPrimitive?.contentOrNull ?: continue
                        val sec = (mObj["timeSeconds"]?.jsonPrimitive?.doubleOrNull ?: 0.0).coerceAtLeast(0.0)
                        val frame = (sec * sampleRate).roundToInt()
                        markers.add(AudioMarkerManifest(label = label, frame = frame, timeSeconds = sec))
                    }
                }

                return GeminiAudioAnalysisResult(
                    summary = summary,
                    timbreDescription = timbre,
                    detectedInstrument = instrument,
                    estimatedRootMidi = rootMidi,
                    estimatedNoteName = noteName,
                    suggestedTitle = title,
                    suggestedMarkers = markers,
                    suggestedSpectralTiltDb = tilt,
                    suggestedFormantShift = formant,
                    rawResponseText = responseText
                )
            } catch (_: Exception) {
            }
        }

        return GeminiAudioAnalysisResult(
            summary = responseText,
            timbreDescription = "",
            detectedInstrument = "Unknown",
            estimatedRootMidi = 60,
            estimatedNoteName = "C4",
            suggestedTitle = "AI-Analyzed-Take",
            suggestedMarkers = emptyList(),
            suggestedSpectralTiltDb = 0.0,
            suggestedFormantShift = 1.0,
            rawResponseText = responseText
        )
    }

    @JvmStatic
    fun formatHttpError(statusCode: Int, responseBody: String?): String {
        val body = responseBody?.trim().orEmpty()
        if (body.isEmpty()) {
            return "Gemini HTTP $statusCode (empty response)"
        }
        try {
            val root = json.parseToJsonElement(body).jsonObject
            val errObj = root["error"]?.jsonObject ?: root
            val message = errObj["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val status = errObj["status"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            var reason = ""
            var consumer = ""
            val details = errObj["details"]?.jsonArray
            if (details != null) {
                for (d in details) {
                    val dObj = d.jsonObject
                    val r = dObj["reason"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (r.isNotEmpty()) {
                        reason = r
                        consumer = dObj["metadata"]?.jsonObject?.get("consumer")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        break
                    }
                }
            }

            if (reason == "API_KEY_SERVICE_BLOCKED") {
                val projInfo = if (consumer.isNotEmpty()) " ($consumer)" else ""
                return "Gemini HTTP $statusCode (API_KEY_SERVICE_BLOCKED): API key is blocked for generativelanguage.googleapis.com$projInfo. Enable 'Generative Language API' & check API key restrictions in Google Cloud Console, or create a key at https://aistudio.google.com/apikey."
            }
            if (reason == "API_KEY_INVALID") {
                return "Gemini HTTP $statusCode (API_KEY_INVALID): Invalid API key. Create or copy a valid key from https://aistudio.google.com/apikey."
            }

            val tag = listOf(status, reason).filter { it.isNotEmpty() }.joinToString(" / ")
            val suffix = if (tag.isNotEmpty()) " ($tag)" else ""
            if (message.isNotEmpty()) {
                return "Gemini HTTP $statusCode$suffix: $message"
            }
        } catch (_: Exception) {
        }
        val oneLine = body.replace(Regex("\\s+"), " ").take(280)
        return "Gemini HTTP $statusCode: $oneLine"
    }

    private fun extractFirstJsonObject(text: String): String? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start >= 0 && end > start) {
            return text.substring(start, end + 1)
        }
        return null
    }
}

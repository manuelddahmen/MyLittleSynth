package one.empty3.audio.sampler.ai

import one.empty3.audio.sampler.core.SampleData
import one.empty3.audio.sampler.core.WavWriter
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

object GeminiAudioClient {

    private const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"

    private val httpClient: HttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(20))
            .build()
    }

    @JvmStatic
    @JvmOverloads
    fun generateSpeechOrAudio(
        apiKey: String,
        model: String,
        prompt: String,
        voiceName: String = "Kore",
        styleInstruction: String? = null,
        targetSampleRate: Int = 44100,
        targetChannels: Int = 2,
        rootMidi: Int = 60
    ): GeminiAudioGenerationResult {
        val resolvedKey = GeminiAudioHelper.resolveApiKey(apiKey)
        require(resolvedKey.isNotBlank()) {
            "Missing Gemini API key. Enter your key or set GEMINI_API_KEY."
        }
        require(prompt.isNotBlank()) { "Prompt must not be blank" }

        val effectiveModel = model.ifBlank { "gemini-2.5-flash-preview-tts" }.removePrefix("models/")
        val encodedModel = URLEncoder.encode(effectiveModel, StandardCharsets.UTF_8)
        val url = "$BASE_URL/$encodedModel:generateContent"

        val body = GeminiAudioHelper.buildTtsRequestJson(
            prompt = prompt,
            voiceName = voiceName,
            styleInstruction = styleInstruction
        )

        val request = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(Duration.ofSeconds(90))
            .header("Content-Type", "application/json; charset=UTF-8")
            .header("x-goog-api-key", resolvedKey)
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
            .build()

        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        if (response.statusCode() !in 200..299) {
            error(GeminiAudioHelper.formatHttpError(response.statusCode(), response.body()))
        }

        return GeminiAudioHelper.parseGenerateContentAudioResponse(
            jsonText = response.body(),
            model = effectiveModel,
            voiceName = voiceName,
            targetSampleRate = targetSampleRate,
            targetChannels = targetChannels,
            rootMidi = rootMidi
        )
    }

    @JvmStatic
    @JvmOverloads
    fun analyzeAudio(
        apiKey: String,
        model: String,
        sampleData: SampleData,
        userQuestion: String = ""
    ): GeminiAudioAnalysisResult {
        val resolvedKey = GeminiAudioHelper.resolveApiKey(apiKey)
        require(resolvedKey.isNotBlank()) {
            "Missing Gemini API key. Enter your key or set GEMINI_API_KEY."
        }
        require(sampleData.frameCount > 0) { "SampleData must not be empty" }

        // Keep inline WAV compact (< ~12 MB base64) by using 16 kHz mono for very long recordings
        val compactSample = if (sampleData.frameCount * sampleData.channels * 2 > 8_000_000) {
            GeminiAudioHelper.convertSampleData(sampleData, targetSampleRate = 16000, targetChannels = 1)
        } else {
            sampleData
        }
        val wavBytes = WavWriter.encode(compactSample, 16)

        val systemPrompt = buildString {
            append("Analyze this audio recording for a synthesizer/sampler workstation. ")
            if (userQuestion.isNotBlank()) {
                append("User request: ").append(userQuestion.trim()).append(". ")
            }
            append(
                """
                Respond ONLY with a valid JSON object matching this schema:
                {
                  "summary": "concise description of what is heard",
                  "timbreDescription": "brightness, harmonics, texture, dynamics",
                  "detectedInstrument": "voice / piano / synth / percussion / guitar / etc",
                  "estimatedRootMidi": 60,
                  "estimatedNoteName": "C4",
                  "suggestedTitle": "Short_Slug_Title",
                  "suggestedSpectralTiltDb": 0.0,
                  "suggestedFormantShift": 1.0,
                  "suggestedMarkers": [
                    {"label": "Attack", "timeSeconds": 0.0}
                  ]
                }
                """.trimIndent()
            )
        }

        val effectiveModel = model.ifBlank { "gemini-3.5-flash-lite" }.removePrefix("models/")
        val encodedModel = URLEncoder.encode(effectiveModel, StandardCharsets.UTF_8)
        val url = "$BASE_URL/$encodedModel:generateContent"

        val body = GeminiAudioHelper.buildAudioAnalysisRequestJson(systemPrompt, wavBytes)
        val request = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(Duration.ofSeconds(90))
            .header("Content-Type", "application/json; charset=UTF-8")
            .header("x-goog-api-key", resolvedKey)
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
            .build()

        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        if (response.statusCode() !in 200..299) {
            error(GeminiAudioHelper.formatHttpError(response.statusCode(), response.body()))
        }

        val text = GeminiAudioHelper.parseGenerateContentTextResponse(response.body())
        return GeminiAudioHelper.parseAnalysisResult(text, sampleData.sampleRate)
    }
}

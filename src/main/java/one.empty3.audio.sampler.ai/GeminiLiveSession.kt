package one.empty3.audio.sampler.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import one.empty3.audio.sampler.core.SampleData
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.atomic.AtomicBoolean
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

/**
 * Bidirectional real-time WebSocket session for the Gemini Live API (BidiGenerateContent).
 * Streams 16 kHz mono PCM microphone chunks and plays back 24 kHz mono PCM responses while buffering
 * the AI audio for export to .e3audio / WAV Sampler / Fourier Engine.
 */
class GeminiLiveSession(
    private val listener: Listener
) {
    interface Listener {
        fun onConnected()
        fun onTextMessage(text: String)
        fun onAudioChunkReceived(pcm24kMono: ByteArray)
        fun onTurnComplete()
        fun onError(errorMessage: String)
        fun onClosed(reason: String)
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val connected = AtomicBoolean(false)
    private val textBuffer = StringBuilder()
    private val capturedResponsePcm = ByteArrayOutputStream()
    private var webSocket: WebSocket? = null
    private var outputLine: SourceDataLine? = null

    val isConnected: Boolean
        get() = connected.get()

    fun connect(
        apiKey: String,
        model: String = "models/gemini-2.5-flash-native-audio-preview-12-2025",
        voiceName: String = "Puck",
        systemInstruction: String = "You are a helpful musical and sound-design assistant."
    ) {
        val resolvedKey = GeminiAudioHelper.resolveApiKey(apiKey)
        require(resolvedKey.isNotBlank()) { "Missing Gemini API key." }
        if (connected.get()) return

        openPlaybackLine()
        synchronized(capturedResponsePcm) {
            capturedResponsePcm.reset()
        }

        val encodedKey = URLEncoder.encode(resolvedKey, StandardCharsets.UTF_8)
        val uri = URI.create(
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$encodedKey"
        )

        val normalizedModel = if (model.startsWith("models/")) model else "models/$model"

        val client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build()

        val wsListener = object : WebSocket.Listener {
            override fun onOpen(webSocket: WebSocket) {
                super.onOpen(webSocket)
                this@GeminiLiveSession.webSocket = webSocket
                val setupJson = buildSetupJson(normalizedModel, voiceName, systemInstruction)
                webSocket.sendText(setupJson, true)
                webSocket.request(1)
            }

            override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*> {
                textBuffer.append(data)
                if (last) {
                    val msg = textBuffer.toString()
                    textBuffer.setLength(0)
                    handleServerMessage(msg)
                }
                webSocket.request(1)
                return CompletableFuture.completedFuture(null)
            }

            override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*> {
                connected.set(false)
                closePlaybackLine()
                listener.onClosed("Closed ($statusCode): $reason")
                return CompletableFuture.completedFuture(null)
            }

            override fun onError(webSocket: WebSocket, error: Throwable) {
                connected.set(false)
                closePlaybackLine()
                listener.onError(error.message ?: error.toString())
            }
        }

        client.newWebSocketBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .buildAsync(uri, wsListener)
            .whenComplete { ws, err ->
                if (err != null) {
                    connected.set(false)
                    closePlaybackLine()
                    listener.onError("WebSocket connect failed: ${err.message}")
                } else {
                    webSocket = ws
                }
            }
    }

    fun sendMicPcm16kChunk(pcm16kMono: ByteArray, length: Int = pcm16kMono.size) {
        val ws = webSocket ?: return
        if (!connected.get() || length <= 0) return
        val slice = if (length == pcm16kMono.size) pcm16kMono else pcm16kMono.copyOf(length)
        val b64 = Base64.getEncoder().encodeToString(slice)
        val payload = buildJsonObject {
            putJsonObject("realtimeInput") {
                putJsonObject("audio") {
                    put("data", b64)
                    put("mimeType", "audio/pcm;rate=16000")
                }
            }
        }
        ws.sendText(payload.toString(), true)
    }

    fun sendTextTurn(text: String) {
        val ws = webSocket ?: return
        if (!connected.get() || text.isBlank()) return
        val payload = buildJsonObject {
            putJsonObject("clientContent") {
                putJsonArray("turns") {
                    add(buildJsonObject {
                        put("role", "user")
                        putJsonArray("parts") {
                            add(buildJsonObject {
                                put("text", text.trim())
                            })
                        }
                    })
                }
                put("turnComplete", true)
            }
        }
        ws.sendText(payload.toString(), true)
    }

    fun clearCapturedAudio() {
        synchronized(capturedResponsePcm) {
            capturedResponsePcm.reset()
        }
    }

    @JvmOverloads
    fun getCapturedSampleData(targetSampleRate: Int = 44100, targetChannels: Int = 2, rootMidi: Int = 60): SampleData? {
        val bytes = synchronized(capturedResponsePcm) {
            capturedResponsePcm.toByteArray()
        }
        if (bytes.size < 4) return null
        return GeminiAudioHelper.decodeAudioBytesToSampleData(
            rawBytes = bytes,
            mimeType = "audio/pcm;rate=24000",
            targetSampleRate = targetSampleRate,
            targetChannels = targetChannels,
            rootMidi = rootMidi
        )
    }

    fun close() {
        connected.set(false)
        try {
            webSocket?.sendClose(WebSocket.NORMAL_CLOSURE, "User closed")
        } catch (_: Exception) {
        }
        webSocket = null
        closePlaybackLine()
    }

    private fun buildSetupJson(model: String, voiceName: String, systemInstruction: String): String {
        val payload = buildJsonObject {
            putJsonObject("setup") {
                put("model", model)
                putJsonObject("generationConfig") {
                    putJsonArray("responseModalities") {
                        add(JsonPrimitive("AUDIO"))
                    }
                    putJsonObject("speechConfig") {
                        putJsonObject("voiceConfig") {
                            putJsonObject("prebuiltVoiceConfig") {
                                put("voiceName", voiceName.ifBlank { "Puck" })
                            }
                        }
                    }
                }
                if (systemInstruction.isNotBlank()) {
                    putJsonObject("systemInstruction") {
                        putJsonArray("parts") {
                            add(buildJsonObject {
                                put("text", systemInstruction.trim())
                            })
                        }
                    }
                }
            }
        }
        return payload.toString()
    }

    private fun handleServerMessage(msg: String) {
        try {
            val obj = json.parseToJsonElement(msg).jsonObject
            if (obj.containsKey("setupComplete")) {
                connected.set(true)
                listener.onConnected()
                return
            }

            obj["error"]?.jsonObject?.let { err ->
                listener.onError(err["message"]?.jsonPrimitive?.contentOrNull ?: err.toString())
                return
            }

            val serverContent = obj["serverContent"]?.jsonObject ?: return
            val parts = serverContent["modelTurn"]?.jsonObject?.get("parts")?.jsonArray
            if (parts != null) {
                for (part in parts) {
                    val pObj = part.jsonObject
                    val text = pObj["text"]?.jsonPrimitive?.contentOrNull
                    if (!text.isNullOrBlank()) {
                        listener.onTextMessage(text)
                    }
                    val inlineData = pObj["inlineData"]?.jsonObject
                    if (inlineData != null) {
                        val b64 = inlineData["data"]?.jsonPrimitive?.contentOrNull
                        if (!b64.isNullOrBlank()) {
                            val pcmBytes = Base64.getDecoder().decode(b64)
                            synchronized(capturedResponsePcm) {
                                capturedResponsePcm.write(pcmBytes)
                            }
                            playPcm24k(pcmBytes)
                            listener.onAudioChunkReceived(pcmBytes)
                        }
                    }
                }
            }

            val outputTranscript = serverContent["outputTranscription"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
            if (!outputTranscript.isNullOrBlank()) {
                listener.onTextMessage(outputTranscript)
            }

            if (serverContent["turnComplete"]?.jsonPrimitive?.contentOrNull == "true") {
                listener.onTurnComplete()
            }
        } catch (ex: Exception) {
            listener.onError("Parse error: ${ex.message}")
        }
    }

    private fun openPlaybackLine() {
        try {
            val fmt = AudioFormat(24000f, 16, 1, true, false)
            val line = AudioSystem.getSourceDataLine(fmt)
            line.open(fmt, 16384)
            line.start()
            outputLine = line
        } catch (_: Exception) {
            outputLine = null
        }
    }

    private fun playPcm24k(pcmBytes: ByteArray) {
        val line = outputLine ?: return
        try {
            line.write(pcmBytes, 0, pcmBytes.size)
        } catch (_: Exception) {
        }
    }

    private fun closePlaybackLine() {
        try {
            outputLine?.stop()
            outputLine?.close()
        } catch (_: Exception) {
        }
        outputLine = null
    }
}

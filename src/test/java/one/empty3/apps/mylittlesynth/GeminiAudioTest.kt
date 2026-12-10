package one.empty3.apps.mylittlesynth

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import one.empty3.audio.sampler.ai.GeminiAudioHelper
import one.empty3.audio.sampler.core.SampleData
import one.empty3.audio.sampler.core.WavWriter
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.Base64
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class GeminiAudioTest {

    private fun makeMonoPcm16Sine(sampleRate: Int, frames: Int, freqHz: Double): ByteArray {
        val bytes = ByteArray(frames * 2)
        for (i in 0 until frames) {
            val v = (0.5 * sin(2.0 * PI * freqHz * i / sampleRate) * 32767.0).toInt().coerceIn(-32768, 32767)
            bytes[i * 2] = (v and 0xff).toByte()
            bytes[i * 2 + 1] = ((v shr 8) and 0xff).toByte()
        }
        return bytes
    }

    @Test
    fun testParsePcmRateFromMimeType() {
        assertEquals(24000, GeminiAudioHelper.parsePcmRateFromMimeType("audio/L16;codec=pcm;rate=24000"))
        assertEquals(16000, GeminiAudioHelper.parsePcmRateFromMimeType("audio/pcm; rate=16000"))
        assertEquals(48000, GeminiAudioHelper.parsePcmRateFromMimeType("audio/pcm;rate=48000"))
        assertEquals(24000, GeminiAudioHelper.parsePcmRateFromMimeType(null))
        assertEquals(24000, GeminiAudioHelper.parsePcmRateFromMimeType("audio/pcm;rate=999999"))
    }

    @Test
    fun testDecodeBase64PcmAndWavToSampleData() {
        // 24 kHz mono PCM (0.1 s = 2400 frames) -> 44.1 kHz stereo (~4410 frames)
        val pcm24k = makeMonoPcm16Sine(24000, 2400, 440.0)
        val b64Pcm = Base64.getEncoder().encodeToString(pcm24k)
        val sampleFromPcm = GeminiAudioHelper.decodeBase64AudioToSampleData(
            base64Data = b64Pcm,
            mimeType = "audio/L16;codec=pcm;rate=24000",
            targetSampleRate = 44100,
            targetChannels = 2,
            rootMidi = 69
        )
        assertEquals(44100, sampleFromPcm.sampleRate)
        assertEquals(2, sampleFromPcm.channels)
        assertEquals(69, sampleFromPcm.rootMidi)
        assertTrue(sampleFromPcm.frameCount in 4405..4415)
        // Left & right channels match from mono expansion
        assertEquals(sampleFromPcm.getSample(100, 0), sampleFromPcm.getSample(100, 1), 1e-5f)

        // WAV inlineData branch
        val srcFloats = FloatArray(1024 * 2) { idx -> if (idx % 2 == 0) 0.25f else -0.25f }
        val wavBytes = WavWriter.encode(SampleData(srcFloats, 22050, 2, 60), 16)
        val b64Wav = Base64.getEncoder().encodeToString(wavBytes)
        val sampleFromWav = GeminiAudioHelper.decodeBase64AudioToSampleData(
            base64Data = b64Wav,
            mimeType = "audio/wav",
            targetSampleRate = 44100,
            targetChannels = 2,
            rootMidi = 60
        )
        assertEquals(44100, sampleFromWav.sampleRate)
        assertEquals(2, sampleFromWav.channels)
        assertEquals(2048, sampleFromWav.frameCount)
    }

    @Test
    fun testDownsampleToMono16kPcm16() {
        val frames44k = 4410 // 0.1 s
        val stereo = FloatArray(frames44k * 2) { 0.4f }
        val pcm16k = GeminiAudioHelper.downsampleToMono16kPcm16(SampleData(stereo, 44100, 2, 60))
        val outFrames = pcm16k.size / 2
        assertTrue(outFrames in 1595..1605)
        val lo = pcm16k[10].toInt() and 0xff
        val hi = pcm16k[11].toInt()
        val valNorm = ((hi shl 8) or lo).toShort() / 32767f
        assertEquals(0.4f, valNorm, 0.01f)
    }

    @Test
    fun testBuildTtsRequestAndParseGenerateContentAudioResponse() {
        val reqJson = GeminiAudioHelper.buildTtsRequestJson(
            prompt = "Hello synth world",
            voiceName = "Kore",
            styleInstruction = "warm and bright"
        )
        val reqObj = Json.parseToJsonElement(reqJson).jsonObject
        val textPart = reqObj["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(textPart.contains("warm and bright"))
        assertTrue(textPart.contains("Hello synth world"))

        val genCfg = reqObj["generationConfig"]!!.jsonObject
        assertEquals("AUDIO", genCfg["responseModalities"]!!.jsonArray[0].jsonPrimitive.content)
        val voiceName = genCfg["speechConfig"]!!.jsonObject["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!.jsonObject["voiceName"]!!.jsonPrimitive.content
        assertEquals("Kore", voiceName)

        val pcm24k = makeMonoPcm16Sine(24000, 1200, 330.0)
        val b64 = Base64.getEncoder().encodeToString(pcm24k)
        val mockResponse = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {
                        "inlineData": {
                          "mimeType": "audio/L16;codec=pcm;rate=24000",
                          "data": "$b64"
                        }
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val result = GeminiAudioHelper.parseGenerateContentAudioResponse(
            jsonText = mockResponse,
            model = "gemini-2.5-flash-preview-tts",
            voiceName = "Kore",
            targetSampleRate = 44100,
            targetChannels = 2,
            rootMidi = 64
        )
        assertEquals("Kore", result.voiceName)
        assertEquals("audio/L16;codec=pcm;rate=24000", result.rawMimeType)
        assertEquals(44100, result.sampleData.sampleRate)
        assertEquals(2, result.sampleData.channels)
        assertEquals(64, result.sampleData.rootMidi)
        assertTrue(result.sampleData.frameCount > 2100)
    }

    @Test
    fun testBuildAnalysisRequestAndParseAnalysisResult() {
        val wavBytes = WavWriter.encode(SampleData(FloatArray(4410) { 0.2f }, 44100, 1, 60), 16)
        val reqJson = GeminiAudioHelper.buildAudioAnalysisRequestJson("Analyze pitch", wavBytes)
        val reqObj = Json.parseToJsonElement(reqJson).jsonObject
        val parts = reqObj["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        assertEquals("Analyze pitch", parts[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("audio/wav", parts[1].jsonObject["inlineData"]!!.jsonObject["mimeType"]!!.jsonPrimitive.content)

        val mockResponse = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {
                        "text": "```json\n{\n  \"summary\": \"Bright analog lead\",\n  \"timbreDescription\": \"Sawtooth brassy harmonics\",\n  \"detectedInstrument\": \"Synth Lead\",\n  \"estimatedRootMidi\": 69,\n  \"estimatedNoteName\": \"A4\",\n  \"suggestedTitle\": \"AnalogLead-A4\",\n  \"suggestedSpectralTiltDb\": 2.5,\n  \"suggestedFormantShift\": 1.1,\n  \"suggestedMarkers\": [\n    {\"label\": \"Attack\", \"timeSeconds\": 0.05},\n    {\"label\": \"Sustain\", \"timeSeconds\": 0.42}\n  ]\n}\n```"
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val rawText = GeminiAudioHelper.parseGenerateContentTextResponse(mockResponse)
        val parsed = GeminiAudioHelper.parseAnalysisResult(rawText, sampleRate = 44100)
        assertEquals("Bright analog lead", parsed.summary)
        assertEquals("Synth Lead", parsed.detectedInstrument)
        assertEquals(69, parsed.estimatedRootMidi)
        assertEquals("A4", parsed.estimatedNoteName)
        assertEquals("AnalogLead-A4", parsed.suggestedTitle)
        assertEquals(2.5, parsed.suggestedSpectralTiltDb, 1e-4)
        assertEquals(1.1, parsed.suggestedFormantShift, 1e-4)
        assertEquals(2, parsed.suggestedMarkers.size)
        assertEquals("Attack", parsed.suggestedMarkers[0].label)
        assertEquals(2205, parsed.suggestedMarkers[0].frame)
        assertTrue(abs(parsed.suggestedMarkers[1].timeSeconds - 0.42) < 1e-6)

        // Plain-text fallback
        val fallback = GeminiAudioHelper.parseAnalysisResult("Simple vocal humming take", sampleRate = 44100)
        assertEquals("Simple vocal humming take", fallback.summary)
        assertEquals(60, fallback.estimatedRootMidi)
        assertTrue(fallback.suggestedMarkers.isEmpty())
    }

    @Test
    fun testFormatHttpError() {
        val blockedJson = """
            {
              "error": {
                "code": 403,
                "message": "Requests to this API generativelanguage.googleapis.com method google.ai.generativelanguage.v1beta.GenerativeService.GenerateContent are blocked.",
                "status": "PERMISSION_DENIED",
                "details": [
                  {
                    "@type": "type.googleapis.com/google.rpc.ErrorInfo",
                    "reason": "API_KEY_SERVICE_BLOCKED",
                    "domain": "googleapis.com",
                    "metadata": {
                      "consumer": "projects/794713328561"
                    }
                  }
                ]
              }
            }
        """.trimIndent()
        val msg = GeminiAudioHelper.formatHttpError(403, blockedJson)
        assertTrue(msg.contains("API_KEY_SERVICE_BLOCKED"))
        assertTrue(msg.contains("projects/794713328561"))
        assertTrue(msg.contains("aistudio.google.com/apikey"))
        assertFalse(msg.contains("\n"))

        val genericMsg = GeminiAudioHelper.formatHttpError(429, """{"error":{"status":"RESOURCE_EXHAUSTED","message":"Quota exceeded"}}""")
        assertEquals("Gemini HTTP 429 (RESOURCE_EXHAUSTED): Quota exceeded", genericMsg)
    }
}

package one.empty3.audio.sampler.core

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

object WavWriter {

    @JvmStatic
    @JvmOverloads
    fun encode(
        sampleData: SampleData,
        bitsPerSample: Int = 16
    ): ByteArray {
        return encode(
            samples = sampleData.samples,
            sampleRate = sampleData.sampleRate,
            channels = sampleData.channels,
            bitsPerSample = bitsPerSample
        )
    }

    @JvmStatic
    @JvmOverloads
    fun encode(
        samples: FloatArray,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int = 16
    ): ByteArray {
        require(sampleRate > 0) { "sampleRate must be > 0" }
        require(channels == 1 || channels == 2) { "channels must be 1 or 2" }
        require(samples.size % channels == 0) { "samples length must be divisible by channels" }
        require(bitsPerSample == 16 || bitsPerSample == 32) { "bitsPerSample must be 16 or 32" }

        val formatTag: Short = if (bitsPerSample == 32) 3 else 1
        val bytesPerSample = bitsPerSample / 8
        val blockAlign = channels * bytesPerSample
        val byteRate = sampleRate * blockAlign
        val dataSize = samples.size * bytesPerSample

        val bb = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte()))
        bb.putInt(36 + dataSize)
        bb.put(byteArrayOf('W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte()))
        bb.put(byteArrayOf('f'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte(), ' '.code.toByte()))
        bb.putInt(16)
        bb.putShort(formatTag)
        bb.putShort(channels.toShort())
        bb.putInt(sampleRate)
        bb.putInt(byteRate)
        bb.putShort(blockAlign.toShort())
        bb.putShort(bitsPerSample.toShort())
        bb.put(byteArrayOf('d'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte()))
        bb.putInt(dataSize)

        if (bitsPerSample == 32) {
            for (sample in samples) {
                bb.putFloat(sample.coerceIn(-1f, 1f))
            }
        } else {
            for (sample in samples) {
                val pcm = (sample.coerceIn(-1f, 1f) * 32767f)
                    .toInt()
                    .coerceIn(-32768, 32767)
                    .toShort()
                bb.putShort(pcm)
            }
        }

        return bb.array()
    }

    @JvmStatic
    fun encodePcm16(
        pcmBytes: ByteArray,
        sampleRate: Int,
        channels: Int
    ): ByteArray {
        require(sampleRate > 0) { "sampleRate must be > 0" }
        require(channels == 1 || channels == 2) { "channels must be 1 or 2" }
        val blockAlign = channels * 2
        require(pcmBytes.size % blockAlign == 0) { "pcmBytes size must align to frame size" }

        val byteRate = sampleRate * blockAlign
        val dataSize = pcmBytes.size

        val bb = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte()))
        bb.putInt(36 + dataSize)
        bb.put(byteArrayOf('W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte()))
        bb.put(byteArrayOf('f'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte(), ' '.code.toByte()))
        bb.putInt(16)
        bb.putShort(1)
        bb.putShort(channels.toShort())
        bb.putInt(sampleRate)
        bb.putInt(byteRate)
        bb.putShort(blockAlign.toShort())
        bb.putShort(16)
        bb.put(byteArrayOf('d'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte()))
        bb.putInt(dataSize)
        bb.put(pcmBytes)
        return bb.array()
    }

    @JvmStatic
    @JvmOverloads
    fun write(
        output: OutputStream,
        sampleData: SampleData,
        bitsPerSample: Int = 16
    ) {
        output.write(encode(sampleData, bitsPerSample))
        output.flush()
    }
}

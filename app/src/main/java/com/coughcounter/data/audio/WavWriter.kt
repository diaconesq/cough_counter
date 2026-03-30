package com.coughcounter.data.audio

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure Kotlin utility for writing 16kHz mono 16-bit PCM samples to a WAV file.
 *
 * WAV format: RIFF/WAVE, little-endian, PCM sub-chunk (format tag = 1).
 * No Android framework dependencies beyond [Log] — safe to unit-test on the JVM
 * with a Robolectric or mock Log setup.
 */
object WavWriter {

    private const val TAG = "WavWriter"

    /** Number of bytes per sample (int16 = 2). */
    private const val BYTES_PER_SAMPLE = 2

    /**
     * Writes [samples] to [outputFile] as a valid WAV file.
     *
     * @param samples     Raw PCM samples at 8 kHz, mono, 16-bit signed.
     * @param outputFile  Destination file; parent directories must already exist.
     * @param sampleRate  Sample rate to embed in the WAV header (default 8 000 Hz).
     * @return `true` on success, `false` if an [IOException] was caught.
     */
    fun write(samples: ShortArray, outputFile: File, sampleRate: Int = 8_000): Boolean {
        return try {
            FileOutputStream(outputFile).use { fos ->
                writeWavHeader(fos, numSamples = samples.size, sampleRate = sampleRate)
                val buf = ByteBuffer
                    .allocate(samples.size * BYTES_PER_SAMPLE)
                    .order(ByteOrder.LITTLE_ENDIAN)
                for (sample in samples) buf.putShort(sample)
                fos.write(buf.array())
            }
            true
        } catch (e: IOException) {
            Log.w(TAG, "Failed to write WAV file: ${outputFile.absolutePath}", e)
            false
        }
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    /**
     * Writes the 44-byte RIFF/WAVE/fmt /data header to [out].
     *
     * Layout (little-endian unless stated):
     * ```
     *  0  ChunkID        "RIFF"              4 bytes  (big-endian ASCII)
     *  4  ChunkSize      36 + dataSize        4 bytes
     *  8  Format         "WAVE"              4 bytes  (big-endian ASCII)
     * 12  Subchunk1ID    "fmt "              4 bytes  (big-endian ASCII)
     * 16  Subchunk1Size  16                  4 bytes
     * 20  AudioFormat    1 (PCM)             2 bytes
     * 22  NumChannels    numChannels         2 bytes
     * 24  SampleRate     sampleRate          4 bytes
     * 28  ByteRate       sampleRate*ch*bps/8 4 bytes
     * 32  BlockAlign     ch*bps/8            2 bytes
     * 34  BitsPerSample  bitsPerSample       2 bytes
     * 36  Subchunk2ID    "data"              4 bytes  (big-endian ASCII)
     * 40  Subchunk2Size  numSamples*ch*bps/8 4 bytes
     * ```
     */
    private fun writeWavHeader(
        out: FileOutputStream,
        numSamples: Int,
        sampleRate: Int = 8_000,
        numChannels: Short = 1,
        bitsPerSample: Short = 16,
    ) {
        val dataSize = numSamples * numChannels * (bitsPerSample / 8)
        val byteRate = sampleRate * numChannels * (bitsPerSample / 8)
        val blockAlign = (numChannels * (bitsPerSample / 8)).toShort()

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            // RIFF chunk descriptor (ASCII tag bytes, no endian conversion needed)
            put('R'.code.toByte()); put('I'.code.toByte())
            put('F'.code.toByte()); put('F'.code.toByte())
            putInt(36 + dataSize)           // ChunkSize
            put('W'.code.toByte()); put('A'.code.toByte())
            put('V'.code.toByte()); put('E'.code.toByte())
            // fmt sub-chunk
            put('f'.code.toByte()); put('m'.code.toByte())
            put('t'.code.toByte()); put(' '.code.toByte())
            putInt(16)                      // Subchunk1Size (PCM = 16)
            putShort(1)                     // AudioFormat   (PCM = 1)
            putShort(numChannels)
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign)
            putShort(bitsPerSample)
            // data sub-chunk
            put('d'.code.toByte()); put('a'.code.toByte())
            put('t'.code.toByte()); put('a'.code.toByte())
            putInt(dataSize)                // Subchunk2Size
        }
        out.write(header.array())
    }
}

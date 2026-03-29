package com.coughcounter.data.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * JVM unit tests for [WavWriter].
 *
 * Verifies:
 * - 44-byte header written correctly (RIFF/WAVE, PCM, 16kHz, mono, 16-bit)
 * - PCM data written little-endian after the header
 * - File size = 44 + numSamples * 2
 * - Empty sample array writes a valid, zero-data WAV
 * - Writing to an unwritable path returns false without throwing
 */
class WavWriterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var outputFile: File

    @Before
    fun setUp() {
        outputFile = tmp.newFile("test.wav")
    }

    // ------------------------------------------------------------------
    // Helper — parse raw bytes as little-endian int
    // ------------------------------------------------------------------
    private fun ByteArray.leInt(offset: Int): Int =
        ByteBuffer.wrap(this, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int

    private fun ByteArray.leShort(offset: Int): Short =
        ByteBuffer.wrap(this, offset, 2).order(ByteOrder.LITTLE_ENDIAN).short

    private fun ByteArray.ascii(offset: Int, len: Int): String =
        String(this, offset, len, Charsets.US_ASCII)

    // ------------------------------------------------------------------
    // Tests
    // ------------------------------------------------------------------

    @Test
    fun `write returns true for valid samples`() {
        val samples = ShortArray(32_000) { it.toShort() }
        assertTrue(WavWriter.write(samples, outputFile))
    }

    @Test
    fun `output file has correct total size`() {
        val numSamples = 16_000
        val samples = ShortArray(numSamples)
        WavWriter.write(samples, outputFile)
        // 44-byte header + 2 bytes per sample
        assertEquals(44L + numSamples * 2L, outputFile.length())
    }

    @Test
    fun `RIFF header chunk id and format are correct`() {
        WavWriter.write(ShortArray(100), outputFile)
        val bytes = outputFile.readBytes()
        assertEquals("RIFF", bytes.ascii(0, 4))
        assertEquals("WAVE", bytes.ascii(8, 4))
    }

    @Test
    fun `fmt subchunk is correct for 16kHz mono 16-bit PCM`() {
        val numSamples = 100
        WavWriter.write(ShortArray(numSamples), outputFile)
        val bytes = outputFile.readBytes()

        assertEquals("fmt ", bytes.ascii(12, 4))
        assertEquals(16, bytes.leInt(16))       // Subchunk1Size
        assertEquals(1.toShort(), bytes.leShort(20))   // AudioFormat = PCM
        assertEquals(1.toShort(), bytes.leShort(22))   // NumChannels = mono
        assertEquals(16_000, bytes.leInt(24))   // SampleRate
        assertEquals(32_000, bytes.leInt(28))   // ByteRate = 16000*1*2
        assertEquals(2.toShort(), bytes.leShort(32))   // BlockAlign = 1*2
        assertEquals(16.toShort(), bytes.leShort(34))  // BitsPerSample
    }

    @Test
    fun `data subchunk id and size are correct`() {
        val numSamples = 200
        WavWriter.write(ShortArray(numSamples), outputFile)
        val bytes = outputFile.readBytes()

        assertEquals("data", bytes.ascii(36, 4))
        assertEquals(numSamples * 2, bytes.leInt(40))  // Subchunk2Size
    }

    @Test
    fun `chunk size field equals 36 plus data size`() {
        val numSamples = 300
        WavWriter.write(ShortArray(numSamples), outputFile)
        val bytes = outputFile.readBytes()
        assertEquals(36 + numSamples * 2, bytes.leInt(4))
    }

    @Test
    fun `PCM samples are written little-endian after header`() {
        val samples = shortArrayOf(0x1234.toShort(), (-1).toShort(), 0x7FFF)
        WavWriter.write(samples, outputFile)
        val bytes = outputFile.readBytes()

        val dataBytes = bytes.copyOfRange(44, bytes.size)
        val buf = ByteBuffer.wrap(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        val read = ShortArray(samples.size) { buf.short }
        assertArrayEquals(samples, read)
    }

    @Test
    fun `empty sample array produces 44-byte WAV with zero data size`() {
        assertTrue(WavWriter.write(ShortArray(0), outputFile))
        assertEquals(44L, outputFile.length())
        val bytes = outputFile.readBytes()
        assertEquals(0, bytes.leInt(40))   // Subchunk2Size = 0
        assertEquals(36, bytes.leInt(4))   // ChunkSize = 36 + 0
    }

    @Test
    fun `write returns false when file path is not writable`() {
        val badFile = File("/nonexistent/path/test.wav")
        assertFalse(WavWriter.write(ShortArray(100), badFile))
    }
}

package org.kena.hub.data

import java.awt.Color
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** Turns whatever was uploaded into a small, upright JPEG with no metadata, so no location is kept. */
internal object Photos {
    const val MAX_UPLOAD_BYTES = 5 * 1024 * 1024
    private const val LONGEST_SIDE = 480
    private const val MAX_PIXELS = 40_000_000L

    fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()

    /** One at a time, because a large picture needs a lot of memory while it is decoded. */
    @Synchronized
    fun shrink(upload: ByteArray): ByteArray {
        if (upload.size > MAX_UPLOAD_BYTES) throw HubDataException("The photo is too big. Use one under 5 MB.")
        if (!isJpeg(upload)) throw HubDataException("The photo must be a JPEG file.")
        val image = try {
            decode(upload)
        } catch (e: HubDataException) {
            throw e
        } catch (e: Exception) {
            throw HubDataException("This photo cannot be read. Try another one.", e)
        }
        return encode(scaleAndTurn(image, orientation(upload)))
    }

    private fun decode(bytes: ByteArray): BufferedImage =
        MemoryCacheImageInputStream(ByteArrayInputStream(bytes)).use { input ->
            val reader = ImageIO.getImageReadersByFormatName("jpeg").next()
            try {
                reader.input = input
                // The size is read from the header first: a tiny file can claim to be enormous.
                val width = reader.getWidth(0)
                val height = reader.getHeight(0)
                if (width.toLong() * height > MAX_PIXELS) throw HubDataException("The photo has too many pixels.")
                val step = max(1, max(width, height) / (LONGEST_SIDE * 2))
                reader.read(0, reader.defaultReadParam.apply { setSourceSubsampling(step, step, 0, 0) })
            } finally {
                reader.dispose()
            }
        }

    private fun scaleAndTurn(image: BufferedImage, orientation: Int): BufferedImage {
        val scale = minOf(1.0, LONGEST_SIDE.toDouble() / max(image.width, image.height))
        val width = max(1, (image.width * scale).roundToInt())
        val height = max(1, (image.height * scale).roundToInt())
        val sideways = orientation >= 5
        val result = BufferedImage(
            if (sideways) height else width, if (sideways) width else height, BufferedImage.TYPE_INT_RGB,
        )
        val w = width.toDouble()
        val h = height.toDouble()
        // The eight EXIF orientations, as transforms of the upright-less picture.
        val turn = when (orientation) {
            2 -> AffineTransform(-1.0, 0.0, 0.0, 1.0, w, 0.0)
            3 -> AffineTransform(-1.0, 0.0, 0.0, -1.0, w, h)
            4 -> AffineTransform(1.0, 0.0, 0.0, -1.0, 0.0, h)
            5 -> AffineTransform(0.0, 1.0, 1.0, 0.0, 0.0, 0.0)
            6 -> AffineTransform(0.0, 1.0, -1.0, 0.0, h, 0.0)
            7 -> AffineTransform(0.0, -1.0, -1.0, 0.0, h, w)
            8 -> AffineTransform(0.0, -1.0, 1.0, 0.0, 0.0, w)
            else -> AffineTransform()
        }
        val graphics = result.createGraphics()
        graphics.transform(turn)
        graphics.drawImage(image.getScaledInstance(width, height, java.awt.Image.SCALE_SMOOTH), 0, 0, Color.WHITE, null)
        graphics.dispose()
        return result
    }

    private fun encode(image: BufferedImage): ByteArray {
        val output = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        try {
            MemoryCacheImageOutputStream(output).use {
                writer.output = it
                val quality = writer.defaultWriteParam.apply {
                    compressionMode = ImageWriteParam.MODE_EXPLICIT
                    compressionQuality = 0.85f
                }
                writer.write(null, IIOImage(image, null, null), quality)
            }
        } finally {
            writer.dispose()
        }
        return output.toByteArray()
    }

    /** Phones often store the picture sideways and note that in EXIF, which is dropped here. 1 means upright. */
    private fun orientation(jpeg: ByteArray): Int = runCatching {
        val data = ByteBuffer.wrap(jpeg)
        var at = 2
        while (at + 4 <= jpeg.size && jpeg[at] == 0xFF.toByte() && jpeg[at + 1] != 0xDA.toByte()) {
            val length = data.getShort(at + 2).toInt() and 0xFFFF
            if (jpeg[at + 1] == 0xE1.toByte() && String(jpeg, at + 4, 4) == "Exif") {
                val tiff = at + 10
                data.order(if (jpeg[tiff] == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
                val directory = tiff + data.getInt(tiff + 4)
                repeat(data.getShort(directory).toInt()) { i ->
                    val entry = directory + 2 + i * 12
                    if (data.getShort(entry).toInt() == 0x0112) {
                        return@runCatching data.getShort(entry + 8).toInt().takeIf { it in 1..8 } ?: 1
                    }
                }
                break
            }
            at += 2 + length
        }
        1
    }.getOrDefault(1)
}

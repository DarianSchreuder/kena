package org.kena.app.scan

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kena.core.MadeUpSchool
import org.kena.core.QrCard

@RunWith(AndroidJUnit4::class)
class QrAndPhotoTest {
    private val qr = MadeUpSchool.cards.map { it.card }.filterIsInstance<QrCard>().first()

    private fun code(text: String, side: Int, format: BarcodeFormat = BarcodeFormat.QR_CODE): Bitmap {
        val bits = QRCodeWriter().encode(text, format, side, side)
        val pixels = IntArray(side * side) { if (bits[it % side, it / side]) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
    }

    /** The code somewhere in a white camera-sized picture, turned by [degrees]. */
    private fun frame(code: Bitmap, degrees: Float): Bitmap {
        val frame = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        canvas.drawColor(Color.WHITE)
        val place = Matrix().apply {
            postTranslate(-code.width / 2f, -code.height / 2f)
            postRotate(degrees)
            postTranslate(500f, 360f)
        }
        canvas.drawBitmap(code, place, Paint(Paint.FILTER_BITMAP_FLAG))
        return frame
    }

    private fun decode(image: Bitmap): List<String?> {
        val scanner = qrScanner()
        try {
            return Tasks.await(scanner.process(InputImage.fromBitmap(image, 0)), 30, TimeUnit.SECONDS).map { it.rawValue }
        } finally {
            scanner.close()
        }
    }

    @Test
    fun mlKitReadsACardTurnedAnyWayAndSmall() {
        for (degrees in listOf(0f, 30f, 45f, 90f, 180f, 270f)) {
            assertEquals("turned $degrees", listOf(qr.token), decode(frame(code(qr.token, 300), degrees)))
        }
        for (degrees in listOf(0f, 45f)) {
            assertEquals("small, turned $degrees", listOf(qr.token), decode(frame(code(qr.token, 110), degrees)))
        }
    }

    private fun jpeg(bytes: ByteArray) = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

    /** A picture with a red patch in its top left corner. */
    private fun marked(width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.BLUE)
        canvas.drawRect(0f, 0f, width / 4f, height / 4f, Paint().apply { color = Color.RED })
        return bitmap
    }

    @Test
    fun aPhotoIsScaledTurnedUprightAndCarriesNoExif() {
        // Where the top left corner of the sensor picture ends up, for each rotation.
        val corners = mapOf(0 to (0 to 0), 90 to (1 to 0), 180 to (1 to 1), 270 to (0 to 1))
        for ((rotation, corner) in corners) {
            val bytes = photoJpeg(marked(4000, 3000), rotation)
            val photo = jpeg(bytes)
            val expected = if (rotation % 180 == 0) 640 to 480 else 480 to 640
            assertEquals("turned $rotation", expected, photo.width to photo.height)
            val pixel = photo.getPixel(
                if (corner.first == 0) 20 else photo.width - 20,
                if (corner.second == 0) 20 else photo.height - 20,
            )
            assertTrue("red corner at $rotation", Color.red(pixel) > 200 && Color.blue(pixel) < 60)
            assertTrue("starts as a JPEG", bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte())
            assertTrue("no EXIF block", "Exif" !in String(bytes, Charsets.ISO_8859_1))
            val exif = ExifInterface(bytes.inputStream())
            assertNull(exif.getAttribute(ExifInterface.TAG_DATETIME))
            assertNull(exif.getAttribute(ExifInterface.TAG_MODEL))
            assertTrue(bytes.size < 1_000_000)
        }
    }

    @Test
    fun awkwardSizesStayWithin640AndSmallPicturesAreNotEnlarged() {
        for ((width, height) in listOf(3023 to 4031, 1279 to 721, 641 to 641)) {
            val photo = jpeg(photoJpeg(marked(width, height), 0))
            assertEquals(640, maxOf(photo.width, photo.height))
        }
        val small = jpeg(photoJpeg(marked(320, 240), 90))
        assertEquals(240 to 320, small.width to small.height)
    }
}

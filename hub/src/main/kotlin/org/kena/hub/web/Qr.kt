package org.kena.hub.web

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.html.FlowContent
import kotlinx.html.HTMLTag
import kotlinx.html.HtmlBlockTag
import kotlinx.html.TagConsumer
import kotlinx.html.visit

private class SvgTag(name: String, attributes: Map<String, String>, consumer: TagConsumer<*>) :
    HTMLTag(name, consumer, attributes, null, false, false), HtmlBlockTag

/** A QR code drawn in the page itself, with the four-module white border scanners need. */
internal fun FlowContent.qrCode(content: String) {
    val hints = mapOf(
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.MARGIN to 4,
        EncodeHintType.CHARACTER_SET to "UTF-8",
    )
    val modules = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
    val path = buildString {
        for (y in 0 until modules.height) {
            for (x in 0 until modules.width) {
                if (modules[x, y]) append("M$x ${y}h1v1h-1z")
            }
        }
    }
    val box = mapOf("viewBox" to "0 0 ${modules.width} ${modules.height}", "class" to "qr", "shape-rendering" to "crispEdges")
    SvgTag("svg", box, consumer).visit {
        SvgTag("path", mapOf("d" to path), consumer).visit {}
    }
}

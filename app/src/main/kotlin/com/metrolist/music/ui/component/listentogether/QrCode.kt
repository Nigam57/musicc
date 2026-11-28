/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component.listentogether

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Encodes [text] as a QR code bitmap, one pixel per module; it is scaled up without smoothing when drawn. */
private fun encodeQr(text: String): ImageBitmap {
    val hints =
        mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            // The quiet zone is drawn as padding around the image instead.
            EncodeHintType.MARGIN to 0,
        )
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
    val pixels = IntArray(matrix.width * matrix.height)
    for (y in 0 until matrix.height) {
        val row = y * matrix.width
        for (x in 0 until matrix.width) {
            pixels[row + x] = if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
    }
    return Bitmap
        .createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
        .asImageBitmap()
}

/** The last encoded code; an invite sheet reopened for the same room reuses it. */
private object QrCodeCache {
    @Volatile
    private var entry: Pair<String, ImageBitmap>? = null

    suspend fun get(text: String): ImageBitmap {
        entry?.takeIf { it.first == text }?.let { return it.second }
        return withContext(Dispatchers.Default) { encodeQr(text) }.also { entry = text to it }
    }
}

/**
 * A scannable QR code for [text]. It is always black on white with a quiet zone, whatever the
 * theme, because scanners need that contrast.
 */
@Composable
fun QrCode(
    text: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = 200.dp,
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, text) {
        value = QrCodeCache.get(text)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .clip(RoundedCornerShape(16.dp))
                .background(Color.White)
                .padding(16.dp)
                .size(size)
                .semantics { this.contentDescription = contentDescription },
    ) {
        bitmap?.let {
            Image(
                bitmap = it,
                contentDescription = null,
                filterQuality = FilterQuality.None,
                modifier = Modifier.size(size),
            )
        }
    }
}

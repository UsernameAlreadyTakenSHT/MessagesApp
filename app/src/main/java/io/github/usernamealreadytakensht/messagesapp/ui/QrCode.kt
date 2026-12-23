package io.github.usernamealreadytakensht.messagesapp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlin.math.floor

/** [content] as a QR code: always black on white, whatever the theme, so that cameras read it. */
@Composable
fun QrCode(content: String, description: String, modifier: Modifier = Modifier) {
    val matrix = remember(content) {
        // Asking for no size gives one cell per module, quiet zone included.
        val hints = mapOf(EncodeHintType.MARGIN to QUIET_ZONE, EncodeHintType.CHARACTER_SET to "UTF-8")
        QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
    }
    Canvas(
        modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White)
            .semantics { contentDescription = description }
    ) {
        // Whole pixels per module, or the seams between them show.
        val cell = floor(size.minDimension / matrix.width).coerceAtLeast(1f)
        val left = floor((size.width - cell * matrix.width) / 2)
        val top = floor((size.height - cell * matrix.height) / 2)
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix[x, y]) drawRect(Color.Black, Offset(left + x * cell, top + y * cell), Size(cell, cell))
            }
        }
    }
}

private const val QUIET_ZONE = 2

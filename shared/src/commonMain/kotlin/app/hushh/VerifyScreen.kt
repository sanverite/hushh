package app.hushh

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import hushh.shared.generated.resources.Res
import hushh.shared.generated.resources.verify_back
import hushh.shared.generated.resources.verify_checking
import hushh.shared.generated.resources.verify_clock_body
import hushh.shared.generated.resources.verify_clock_title
import hushh.shared.generated.resources.verify_done
import hushh.shared.generated.resources.verify_failure_body
import hushh.shared.generated.resources.verify_failure_title
import hushh.shared.generated.resources.verify_my_code_hint
import hushh.shared.generated.resources.verify_scan_hint
import hushh.shared.generated.resources.verify_scan_point
import hushh.shared.generated.resources.verify_success_body
import hushh.shared.generated.resources.verify_success_title
import hushh.shared.generated.resources.verify_tab_my_code
import hushh.shared.generated.resources.verify_tab_scan
import hushh.shared.generated.resources.verify_title
import hushh.shared.generated.resources.verify_try_again
import org.jetbrains.compose.resources.stringResource
import qrcode.raw.QRCodeProcessor

/**
 * The platform's camera, showing a viewfinder and reporting the text of each QR code it sees.
 * Android uses CameraX with ML Kit's bundled model and iOS AVFoundation; both work offline.
 */
typealias ScanQr = @Composable (modifier: Modifier, onScanned: (String) -> Unit) -> Unit

/** Where a scan has got to. */
sealed interface VerifyResult {
    data object Checking : VerifyResult
    data class Verified(val nickname: String) : VerifyResult
    data object NoMatch : VerifyResult
    data object ClockWrong : VerifyResult
}

/**
 * Verify (FR-7): "My code" shows this phone's [code] with its Nickname and short code; "Scan" shows
 * the camera until a code is scanned, then the [result].
 */
@Composable
fun VerifyScreen(
    code: String?,
    nickname: String,
    shortCode: String,
    scanning: Boolean,
    result: VerifyResult?,
    scanQr: ScanQr?,
    onTab: (scanning: Boolean) -> Unit,
    onScanned: (String) -> Unit,
    onTryAgain: () -> Unit,
    onBack: () -> Unit,
    logo: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(Res.string.verify_back)) }
            Text(stringResource(Res.string.verify_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            logo()
        }
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Row(Modifier.padding(4.dp)) {
                TabButton(stringResource(Res.string.verify_tab_my_code), !scanning, Modifier.weight(1f)) { onTab(false) }
                TabButton(stringResource(Res.string.verify_tab_scan), scanning, Modifier.weight(1f)) { onTab(true) }
            }
        }
        Spacer(Modifier.height(24.dp))
        when {
            !scanning -> MyCode(code, nickname, shortCode)
            result == null -> Scan(scanQr, onScanned)
            else -> Result(result, onTryAgain, onBack)
        }
    }
}

@Composable
private fun TabButton(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(10.dp))
            .background(if (selected) MaterialTheme.colorScheme.background else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MyCode(code: String?, nickname: String, shortCode: String) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(48.dp))
        if (code != null) QrCode(code, Modifier.fillMaxWidth(0.7f))
        Spacer(Modifier.height(20.dp))
        Text(nickname, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Text(
                shortCode,
                Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(Res.string.verify_my_code_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** [text] as a QR code, dark on a white card with a quiet zone, so any camera reads it in dark mode too. */
@Composable
private fun QrCode(text: String, modifier: Modifier) {
    val modules = remember(text) { QRCodeProcessor(text).encode().map { row -> row.map { it.dark } } }
    Surface(modifier.aspectRatio(1f), shape = RoundedCornerShape(16.dp), color = Color.White) {
        Canvas(Modifier.padding(16.dp)) {
            val cell = size.width / modules.size
            for ((y, row) in modules.withIndex()) for ((x, dark) in row.withIndex()) {
                // A hair larger than a cell, so no seams show between modules.
                if (dark) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
            }
        }
    }
}

@Composable
private fun Scan(scanQr: ScanQr?, onScanned: (String) -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.8f).clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainer),
            contentAlignment = Alignment.Center,
        ) {
            scanQr?.invoke(Modifier.fillMaxSize(), onScanned)
            val accent = MaterialTheme.colorScheme.primary
            Canvas(Modifier.fillMaxWidth(0.6f).aspectRatio(1f)) {
                val arm = size.width * 0.2f
                val stroke = 4.dp.toPx()
                for ((cx, cy) in listOf(0f to 0f, size.width to 0f, 0f to size.height, size.width to size.height)) {
                    val dx = if (cx == 0f) arm else -arm
                    val dy = if (cy == 0f) arm else -arm
                    drawLine(accent, Offset(cx, cy), Offset(cx + dx, cy), stroke)
                    drawLine(accent, Offset(cx, cy), Offset(cx, cy + dy), stroke)
                }
            }
            Text(
                stringResource(Res.string.verify_scan_point),
                Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp),
                color = Color.White,
            )
        }
        Spacer(Modifier.height(20.dp))
        Text(
            stringResource(Res.string.verify_scan_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun Result(result: VerifyResult, onTryAgain: () -> Unit, onDone: () -> Unit) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            when (result) {
                VerifyResult.Checking -> {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(20.dp))
                    Text(stringResource(Res.string.verify_checking), style = MaterialTheme.typography.bodyLarge)
                }
                is VerifyResult.Verified -> Outcome(
                    { Shield(48.dp, MaterialTheme.colorScheme.primary) }, MaterialTheme.colorScheme.primaryContainer,
                    stringResource(Res.string.verify_success_title, result.nickname),
                    stringResource(Res.string.verify_success_body, result.nickname),
                )
                VerifyResult.NoMatch, VerifyResult.ClockWrong -> Outcome(
                    { Icon(Icons.Outlined.Warning, null, Modifier.size(48.dp), tint = Danger) }, Danger.copy(alpha = 0.16f),
                    stringResource(if (result == VerifyResult.NoMatch) Res.string.verify_failure_title else Res.string.verify_clock_title),
                    stringResource(if (result == VerifyResult.NoMatch) Res.string.verify_failure_body else Res.string.verify_clock_body),
                )
            }
        }
        if (result == VerifyResult.NoMatch || result == VerifyResult.ClockWrong) {
            Button(onClick = onTryAgain, Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp)) {
                Text(stringResource(Res.string.verify_try_again), fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(12.dp))
        }
        if (result != VerifyResult.Checking) {
            // "Message <name>" replaces Done here once Direct Messages exist (#26).
            OutlinedButton(onClick = onDone, Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp)) {
                Text(stringResource(Res.string.verify_done), fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun Outcome(icon: @Composable () -> Unit, circle: Color, title: String, body: String) {
    Surface(Modifier.size(112.dp), shape = CircleShape, color = circle) { Box(contentAlignment = Alignment.Center) { icon() } }
    Spacer(Modifier.height(24.dp))
    Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    Spacer(Modifier.height(12.dp))
    Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

/** The Verified badge: a shield with a tick. */
@Composable
fun Shield(size: Dp, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(w * 0.08f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val shield = Path().apply {
            moveTo(w * 0.5f, h * 0.08f)
            lineTo(w * 0.85f, h * 0.22f)
            cubicTo(w * 0.85f, h * 0.55f, w * 0.72f, h * 0.8f, w * 0.5f, h * 0.92f)
            cubicTo(w * 0.28f, h * 0.8f, w * 0.15f, h * 0.55f, w * 0.15f, h * 0.22f)
            close()
        }
        drawPath(shield, color, style = stroke)
        val tick = Path().apply {
            moveTo(w * 0.35f, h * 0.5f)
            lineTo(w * 0.46f, h * 0.61f)
            lineTo(w * 0.66f, h * 0.4f)
        }
        drawPath(tick, color, style = stroke)
    }
}

/** The fingerprint's first 8 bytes, as "3F9A 12C0 77E1 B04D", for reading aloud. */
fun shortCode(peerIdHex: String) = peerIdHex.uppercase().chunked(4).joinToString(" ")

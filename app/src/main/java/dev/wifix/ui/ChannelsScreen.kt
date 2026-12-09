@file:OptIn(ExperimentalMaterial3Api::class)

package dev.wifix.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.wifix.AppViewModel
import dev.wifix.wifi.AccessPoint
import dev.wifix.wifi.ApFilter
import dev.wifix.wifi.Band
import kotlin.math.ceil
import kotlin.math.max

private data class BandAxis(val fMin: Float, val fMax: Float, val channels: List<Int>, val chStepMhz: Float)

private fun axisFor(b: Band) = when (b) {
    Band.B24 -> BandAxis(2400f, 2495f, (1..14).toList(), 5f)
    Band.B5 -> BandAxis(5150f, 5895f, (36..177 step 4).toList(), 20f)
    Band.B6 -> BandAxis(5935f, 7125f, (1..233 step 4).toList(), 20f)
    Band.OTHER -> BandAxis(2400f, 7125f, emptyList(), 20f)
}

private fun chFreq(b: Band, ch: Int): Float = when (b) {
    Band.B24 -> if (ch == 14) 2484f else 2407f + ch * 5
    Band.B5 -> 5000f + ch * 5
    Band.B6 -> 5950f + ch * 5
    Band.OTHER -> 0f
}

private val PALETTE = listOf(
    0xFF4285F4, 0xFFDB4437, 0xFF0F9D58, 0xFFF4B400, 0xFFAB47BC, 0xFF00ACC1,
    0xFFFF7043, 0xFF9E9D24, 0xFF5C6BC0, 0xFFEC407A, 0xFF26A69A, 0xFF8D6E63,
).map { Color(it) }

private fun colorFor(ap: AccessPoint) = PALETTE[Math.floorMod(ap.bssid.hashCode(), PALETTE.size)]

private const val MIN_DBM = -95f
private const val MAX_DBM = -20f

/** Geometria del grafico, condivisa tra disegno e tocco. */
private class Geo(
    val left: Float, val right: Float, val top: Float, val bottom: Float,
    val vMin: Float, val vMax: Float,
) {
    fun x(f: Float) = left + (f - vMin) / (vMax - vMin) * (right - left)
    fun y(dbm: Float) = bottom - (dbm.coerceIn(MIN_DBM, MAX_DBM) - MIN_DBM) / (MAX_DBM - MIN_DBM) * (bottom - top)
    fun freqAt(px: Float) = vMin + (px - left) / (right - left) * (vMax - vMin)

    /** Altezza (y in pixel) della campana di [ap] nel punto x, o null se x è fuori dalla campana. */
    fun bellYAt(ap: AccessPoint, px: Float): Float? {
        val half = ap.widthMhz / 2f
        val f = freqAt(px)
        val d = (f - ap.centerFrequency) / half
        if (d < -1f || d > 1f) return null
        val peak = y(ap.rssi.toFloat())
        return bottom - (bottom - peak) * (1f - d * d)
    }
}

@Composable
fun ChannelsScreen(vm: AppViewModel) {
    val aps by vm.scanner.results.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val networks by vm.tracker.networks.collectAsStateWithLifecycle()
    var band by rememberSaveable { mutableStateOf(Band.B5) }
    val bands = listOf(Band.B24, Band.B5, Band.B6)
    val axis = axisFor(band)

    // Finestra visibile in MHz (zoom/pan), una per banda
    var vMin by remember(band) { mutableFloatStateOf(axis.fMin) }
    var vMax by remember(band) { mutableFloatStateOf(axis.fMax) }
    var selected by remember { mutableStateOf<AccessPoint?>(null) }
    var details by remember { mutableStateOf<AccessPoint?>(null) }
    var connectTo by remember { mutableStateOf<AccessPoint?>(null) }

    val list = aps.distinctBy { it.bssid + it.frequency }.filter { it.band == band && filter.matches(it) }
    val currentList by rememberUpdatedState(list)
    val connected = networks.values.mapNotNull { it.bssid.ifBlank { null } }.toSet()

    val onSurface = MaterialTheme.colorScheme.onSurface
    val grid = MaterialTheme.colorScheme.outlineVariant
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            bands.forEachIndexed { i, b ->
                SegmentedButton(
                    selected = band == b,
                    onClick = { band = b; selected = null },
                    shape = SegmentedButtonDefaults.itemShape(i, bands.size),
                ) { Text(b.label) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                "${list.size} AP su ${band.label}" + if (filter.active) " (filtro attivo)" else "",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f),
            )
            val zoomed = vMin > axis.fMin + 1 || vMax < axis.fMax - 1
            if (zoomed) TextButton(onClick = { vMin = axis.fMin; vMax = axis.fMax }) { Text("Vista intera") }
        }

        Canvas(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .pointerInput(band) {
                    // Pinch = zoom orizzontale attorno alle dita, trascinamento = scorrimento
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        val left = 36.dp.toPx()
                        val plotW = (size.width - left - 8.dp.toPx()).coerceAtLeast(1f)
                        val full = axis.fMax - axis.fMin
                        val width = vMax - vMin
                        val newWidth = (width / zoom).coerceIn(axis.chStepMhz * 2, full)
                        val rel = ((centroid.x - left) / plotW).coerceIn(0f, 1f)
                        val anchor = vMin + rel * width
                        var newMin = anchor - rel * newWidth - pan.x / plotW * newWidth
                        newMin = newMin.coerceIn(axis.fMin, axis.fMax - newWidth)
                        vMin = newMin
                        vMax = newMin + newWidth
                    }
                }
                .pointerInput(band) {
                    detectTapGestures(
                        onDoubleTap = { vMin = axis.fMin; vMax = axis.fMax },
                        onTap = { pos ->
                            val g = Geo(
                                36.dp.toPx(), size.width - 8.dp.toPx(), 8.dp.toPx(), size.height - 24.dp.toPx(),
                                vMin, vMax,
                            )
                            val tol = 16.dp.toPx()
                            // AP la cui campana passa più vicino al punto toccato (sotto o appena sopra la curva)
                            val hit = currentList.mapNotNull { ap ->
                                val by = g.bellYAt(ap, pos.x) ?: return@mapNotNull null
                                if (pos.y < by - tol) null else ap to (pos.y - by)
                            }.minByOrNull { it.second }?.first
                            selected = hit
                            if (hit != null) details = hit
                        },
                    )
                },
        ) {
            val g = Geo(36.dp.toPx(), size.width - 8.dp.toPx(), 8.dp.toPx(), size.height - 24.dp.toPx(), vMin, vMax)
            val text = Paint().apply {
                isAntiAlias = true
                textSize = 10.dp.toPx()
                color = labelColor.toArgb()
            }

            // Griglia dBm
            var d = -90
            while (d <= -20) {
                val yy = g.y(d.toFloat())
                drawLine(grid, Offset(g.left, yy), Offset(g.right, yy), 1f)
                drawContext.canvas.nativeCanvas.drawText("$d", 2f, yy + 4.dp.toPx(), text)
                d += 10
            }

            // Canali visibili, etichette diradate in base allo zoom
            val pxPerStep = axis.chStepMhz / (vMax - vMin) * (g.right - g.left)
            val every = max(1, ceil(28.dp.toPx() / pxPerStep).toInt())
            axis.channels.forEachIndexed { i, ch ->
                val f = chFreq(band, ch)
                if (f < vMin || f > vMax) return@forEachIndexed
                val xx = g.x(f)
                drawLine(grid, Offset(xx, g.bottom), Offset(xx, g.bottom + 4.dp.toPx()), 1f)
                if (i % every == 0) {
                    val w = text.measureText("$ch")
                    drawContext.canvas.nativeCanvas.drawText("$ch", xx - w / 2, size.height - 6.dp.toPx(), text)
                }
            }

            // Campane (le più deboli dietro)
            val ssidPaint = Paint(text).apply { textSize = 11.dp.toPx() }
            clipRect(g.left, 0f, g.right, g.bottom + 1f) {
                list.sortedBy { it.rssi }.forEach { ap ->
                    val col = colorFor(ap)
                    val half = ap.widthMhz / 2f
                    val xl = g.x(ap.centerFrequency - half)
                    val xr = g.x(ap.centerFrequency + half)
                    if (xr < g.left || xl > g.right) return@forEach
                    val yt = g.y(ap.rssi.toFloat())
                    // Quadratica con controllo a 2x: il picco cade esattamente su yt
                    val cy = g.bottom - (g.bottom - yt) * 2f
                    val p = Path().apply {
                        moveTo(xl, g.bottom)
                        quadraticTo((xl + xr) / 2f, cy, xr, g.bottom)
                    }
                    val isSel = selected?.bssid == ap.bssid
                    val isConn = ap.bssid in connected
                    drawPath(p, col.copy(alpha = if (isSel) 0.35f else 0.15f))
                    drawPath(
                        p, col,
                        style = Stroke(width = (if (isSel || isConn) 4.dp else 2.dp).toPx()),
                    )
                    ssidPaint.color = col.toArgb()
                    ssidPaint.isFakeBoldText = isSel || isConn
                    val label = ap.displaySsid
                    val w = ssidPaint.measureText(label)
                    drawContext.canvas.nativeCanvas.drawText(label, (xl + xr) / 2 - w / 2, yt - 4.dp.toPx(), ssidPaint)
                }
            }
            drawLine(onSurface, Offset(g.left, g.bottom), Offset(g.right, g.bottom), 1.5f)
        }
        Text(
            "Pizzica per zoomare, trascina per scorrere, doppio tocco per la vista intera. Tocca una campana per i dettagli.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    details?.let { ap ->
        ApDetailsDialog(
            vm = vm,
            ap = ap,
            onDismiss = { details = null },
            onConnect = { details = null; connectTo = ap },
            onOnlyThis = { vm.setFilter(ApFilter(query = ap.ssid.ifBlank { ap.bssid }, exact = true)); details = null },
        )
    }
    connectTo?.let { ap -> ApConnectDialog(vm, ap) { connectTo = null } }
}

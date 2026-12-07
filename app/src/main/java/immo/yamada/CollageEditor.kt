package immo.yamada

import android.graphics.Paint
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.Slider
import io.github.suqi8.coui.kmp.basic.Switch
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlin.math.roundToInt

@Composable
internal fun CollageEditor(
    layers: List<CollageLayer>,
    previewSurface: Color,
    opacity: Int,
    grayscale: Boolean,
    busy: Boolean,
    changed: Boolean,
    error: Boolean,
    onLayersChange: ((List<CollageLayer>) -> List<CollageLayer>) -> Unit,
    onAdd: () -> Unit,
    onSave: () -> Unit,
) {
    var selection by rememberSaveable { mutableIntStateOf(0) }
    val selected = selection.coerceIn(0, layers.lastIndex.coerceAtLeast(0))
    val layer = layers.getOrNull(selected)
    val cardShape = RoundedCornerShape(percent = PhotoCollage.CORNER_PERCENT)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.collage_bounds), fontSize = 14.sp)
        Box(
            Modifier.fillMaxWidth().aspectRatio(PhotoCollage.ASPECT)
                .clip(cardShape).background(previewSurface)
                .border(1.dp, COUITheme.colorScheme.outline, cardShape),
            contentAlignment = Alignment.Center,
        ) {
            if (layers.isEmpty()) {
                Text(stringResource(R.string.collage_empty), color = Color.White, fontSize = 14.sp)
            } else {
                CollageCanvas(layers, selected, opacity, grayscale, !busy, { selection = it }) { index, x, y ->
                    onLayersChange { latest -> latest.toMutableList().apply {
                        this[index] = this[index].copy(
                            x = (this[index].x + x).coerceIn(0f, 1f),
                            y = (this[index].y + y).coerceIn(0f, 1f),
                        )
                    } }
                }
            }
        }
        Button(onClick = onAdd, enabled = !busy && layers.size < PhotoCollage.LIMIT, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.collage_add))
        }
        if (layer != null) {
            Text(stringResource(R.string.collage_layers), fontSize = 14.sp)
            if (layers.size > 1) {
                SegmentButton(
                    items = layers.indices.map { (it + 1).toString() },
                    selectedIndex = selected,
                    onSelectedIndexChange = { selection = it },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Button(
                onClick = {
                    onLayersChange { latest ->
                        latest.toMutableList().apply { this[selected] = this[selected].fillWidget() }
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.collage_fill_widget)) }
            Text(stringResource(R.string.photo_scale, (layer.scale * 100).roundToInt()), fontSize = 16.sp)
            Slider(
                value = layer.scale,
                enabled = !busy,
                onValueChange = { scale ->
                    onLayersChange { latest ->
                        latest.toMutableList().apply { this[selected] = this[selected].copy(scale = scale) }
                    }
                },
                valueRange = PhotoCollage.MIN_SCALE..PhotoCollage.MAX_SCALE,
                modifier = Modifier.fillMaxWidth(),
            )
            val rotationLabel = stringResource(R.string.collage_rotation, layer.rotation)
            Text(rotationLabel, fontSize = 16.sp)
            Slider(
                value = layer.rotation.toFloat(),
                enabled = !busy,
                onValueChange = { angle ->
                    onLayersChange { latest ->
                        latest.toMutableList().apply { this[selected] = this[selected].copy(rotation = angle.roundToInt()) }
                    }
                },
                valueRange = -180f..180f,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = rotationLabel },
            )
            WidgetOptionToggle(stringResource(R.string.remove_photo_background), layer.removeBackground, enabled = !busy) { remove ->
                onLayersChange { latest ->
                    latest.toMutableList().apply { this[selected] = this[selected].copy(removeBackground = remove) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        onLayersChange { latest -> latest.toMutableList().apply { add(removeAt(selected)) } }
                        selection = layers.lastIndex
                    },
                    enabled = !busy && selected != layers.lastIndex,
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.collage_front)) }
                Button(
                    onClick = { onLayersChange { latest -> latest.toMutableList().apply { removeAt(selected) } } },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.collage_remove)) }
            }
        }
        if (error) Text(stringResource(R.string.collage_error), fontSize = 14.sp)
        Button(onClick = onSave, enabled = changed && !busy, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.collage_save))
        }
    }
}

@Composable
internal fun PhotoColorSelector(grayscale: Boolean, busy: Boolean, onChange: (Boolean) -> Unit) {
    SegmentButton(
        items = listOf(stringResource(R.string.photo_color), stringResource(R.string.photo_grayscale)),
        selectedIndex = if (grayscale) 1 else 0,
        onSelectedIndexChange = { if (!busy) onChange(it == 1) },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun WidgetOptionToggle(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), fontSize = 16.sp)
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}

@Composable
private fun CollageCanvas(
    layers: List<CollageLayer>,
    selection: Int,
    opacity: Int,
    grayscale: Boolean,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
    onMove: (Int, Float, Float) -> Unit,
) {
    val sources = layers.map { WidgetBitmaps.Layer(it.source, it.removeBackground) }
    val selectedOutline = COUITheme.colorScheme.primary
    val loaded by produceState(emptyMap<WidgetBitmaps.Layer, android.graphics.Bitmap>(), sources) {
        value = buildMap {
            for (source in sources.distinct()) {
                WidgetBitmaps.load(source)?.let { put(source, it) }
            }
        }
    }
    val bitmaps = remember(sources, loaded) { sources.map { loaded[it] ?: WidgetBitmaps.cached(it) } }
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    val groupPaint = remember { Paint() }
    val monochrome = remember { ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }) }
    val currentLayers by rememberUpdatedState(layers)
    val currentBitmaps by rememberUpdatedState(bitmaps)
    val select by rememberUpdatedState(onSelect)
    val move by rememberUpdatedState(onMove)

    fun hit(at: Offset, width: Float, height: Float): Int =
        currentLayers.indices.reversed().firstOrNull { index ->
            val bitmap = currentBitmaps.getOrNull(index) ?: return@firstOrNull false
            PhotoCollage.contains(currentLayers[index], bitmap, width, height, at.x, at.y)
        } ?: -1

    Canvas(
        Modifier.fillMaxWidth().aspectRatio(PhotoCollage.ASPECT)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { point ->
                    val index = hit(point, size.width.toFloat(), size.height.toFloat())
                    if (index >= 0) select(index)
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                var dragging = -1
                detectDragGestures(
                    onDragStart = { point ->
                        dragging = hit(point, size.width.toFloat(), size.height.toFloat())
                        if (dragging >= 0) select(dragging)
                    },
                ) { _, delta ->
                    if (dragging >= 0) move(dragging, delta.x / size.width, delta.y / size.height)
                }
            },
    ) {
        drawIntoCanvas {
            val canvas = it.nativeCanvas
            groupPaint.alpha = (opacity / 100f * 255).roundToInt()
            groupPaint.colorFilter = if (grayscale) monochrome else null
            val alphaLayer = canvas.saveLayer(0f, 0f, size.width, size.height, groupPaint)
            for ((index, layer) in layers.withIndex()) {
                val bitmap = bitmaps[index] ?: continue
                val bounds = PhotoCollage.bounds(layer, bitmap, size.width, size.height)
                PhotoCollage.drawLayer(canvas, layer, bitmap, bounds, paint)
            }
            canvas.restoreToCount(alphaLayer)
        }
        val selected = bitmaps.getOrNull(selection)
        if (selected != null) {
            val layer = layers[selection]
            val bounds = PhotoCollage.bounds(layer, selected, size.width, size.height)
            rotate(layer.rotation.toFloat(), Offset(bounds.centerX(), bounds.centerY())) {
                drawRect(
                    color = selectedOutline,
                    topLeft = Offset(bounds.left, bounds.top),
                    size = Size(bounds.width(), bounds.height()),
                    style = Stroke(1.5.dp.toPx()),
                )
            }
        }
    }
}

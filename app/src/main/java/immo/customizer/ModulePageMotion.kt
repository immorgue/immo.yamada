package immo.customizer

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CompletableDeferred
import kotlin.math.roundToInt

internal class ModulePageMotion(val anchor: ModuleCardFrame?, opening: Boolean) {
    private val animation = Animatable(if (opening) 0f else 1f)
    private val pageReady = CompletableDeferred<Unit>()
    val progress get() = animation.value

    fun onPageDrawn() {
        pageReady.complete(Unit)
    }

    suspend fun seek(progress: Float) = animation.snapTo(progress.coerceIn(0f, 1f))

    suspend fun settle(open: Boolean) {
        if (open && progress == 0f) {
            pageReady.await()
            withFrameNanos { }
        }
        val target = if (open) 1f else 0f
        val remaining = kotlin.math.abs(target - progress)
        if (remaining < .001f) return
        val spec = if (open && anchor != null) {
            spring(dampingRatio = 1f, stiffness = 240f, visibilityThreshold = .001f)
        } else {
            val baseDuration = if (anchor != null) 500 else if (open) 280 else 240
            val duration = (baseDuration * remaining).roundToInt().coerceAtLeast(80)
            tween(duration, easing = if (open) openEasing else closeEasing)
        }
        animation.animateTo(target, spec)
    }

    companion object {
        private val openEasing = CubicBezierEasing(.30f, 0f, .30f, 1f)
        private val closeEasing = CubicBezierEasing(.34f, 0f, .22f, 1f)
    }
}

internal class ModuleCardFrame(val bounds: Rect, val image: GraphicsLayer?)

internal class ModuleCardAnchor(private val image: GraphicsLayer) {
    var coordinates: LayoutCoordinates? = null

    fun frameIn(host: LayoutCoordinates?): ModuleCardFrame? {
        val card = coordinates ?: return null
        if (host?.isAttached != true || !card.isAttached) return null
        val viewport = Rect(0f, 0f, host.size.width.toFloat(), host.size.height.toFloat())
        val bounds = host.localBoundingBoxOf(card, clipBounds = false).intersect(viewport)
        if (bounds.width <= 0f || bounds.height <= 0f) return null
        val fullCard = bounds.width >= card.size.width - 1f && bounds.height >= card.size.height - 1f
        return ModuleCardFrame(bounds, image.takeIf { fullCard })
    }
}

@Composable
internal fun <Key> rememberModuleCardAnchor(
    anchors: MutableMap<Key, ModuleCardAnchor>,
    key: Key,
): Modifier {
    val image = rememberGraphicsLayer()
    val anchor = remember(image) { ModuleCardAnchor(image) }
    DisposableEffect(anchors, key, anchor) {
        anchors[key] = anchor
        onDispose { if (anchors[key] === anchor) anchors.remove(key) }
    }
    return Modifier.onPlaced { anchor.coordinates = it }
        .onGloballyPositioned { anchor.coordinates = it }.drawWithContent {
        image.record {
            this@drawWithContent.drawContent()
        }
        drawLayer(image)
    }
}

internal fun Modifier.modulePageMotion(
    motion: ModulePageMotion,
    cardColor: Color,
    pageColor: Color,
) = drawWithCache {
    val path = Path()
    val opacity = Paint()
    onDrawWithContent {
        val t = motion.progress
        if (t <= 0f) {
            clipRect(right = 0f) { this@onDrawWithContent.drawContent() }
            motion.onPageDrawn()
            return@onDrawWithContent
        }
        if (t >= 1f) {
            drawContent()
            return@onDrawWithContent
        }
        val frame = motion.anchor
        if (frame == null) {
            val scale = lerp(.96f, 1f, t)
            scale(scale, scale) {
                drawIntoCanvas { canvas ->
                    opacity.alpha = t
                    canvas.saveLayer(Rect(0f, 0f, size.width, size.height), opacity)
                    try { this@onDrawWithContent.drawContent() } finally { canvas.restore() }
                }
            }
        } else {
            val anchor = frame.bounds
            drawRect(Color.Black.copy(alpha = t * (68f / 255f)))
            val bounds = Rect(
                lerp(anchor.left, 0f, t), lerp(anchor.top, 0f, t),
                lerp(anchor.right, size.width, t), lerp(anchor.bottom, size.height, t),
            )
            val cornerGrowth = smoothStep((t / .27f).coerceIn(0f, 1f))
            val cornerFlattening = smoothStep(((t - .76f) / .24f).coerceIn(0f, 1f))
            val cornerRadius = lerp(18.dp.toPx(), 42.dp.toPx(), cornerGrowth) * (1f - cornerFlattening)
            val radius = minOf(cornerRadius, bounds.width / 2f, bounds.height / 2f)
            path.apply {
                rewind()
                addRoundRect(RoundRect(bounds, CornerRadius(radius)))
            }
            clipPath(path) {
                val image = frame.image?.takeIf { !it.isReleased && it.size.width > 0 && it.size.height > 0 }
                val reveal = ((t - .06f) / .60f).coerceIn(0f, 1f)
                val revealPage = smoothStep(reveal)
                val shellAlpha = if (image == null) (t / .22f).coerceAtMost(1f) else 1f
                drawRect(lerp(cardColor, pageColor, (t / .75f).coerceAtMost(1f)).copy(alpha = shellAlpha))
                if (image != null && revealPage < 1f) {
                    val imageScale = minOf(bounds.width / image.size.width, bounds.height / image.size.height)
                    translate(
                        bounds.center.x - image.size.width * imageScale / 2f,
                        bounds.center.y - image.size.height * imageScale / 2f,
                    ) {
                        scale(imageScale, imageScale, Offset.Zero) { drawLayer(image) }
                    }
                }
                if (revealPage >= 1f) {
                    translate(top = bounds.top * .72f) { this@onDrawWithContent.drawContent() }
                } else if (revealPage > 0f) {
                    drawIntoCanvas { canvas ->
                        opacity.alpha = revealPage
                        canvas.saveLayer(bounds, opacity)
                        try {
                            translate(top = bounds.top * .72f) { this@onDrawWithContent.drawContent() }
                        } finally {
                            canvas.restore()
                        }
                    }
                }
            }
        }
    }
}

private fun smoothStep(t: Float): Float = t * t * (3f - 2f * t)

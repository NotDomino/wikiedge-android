package com.dom.wikiedge.ui.chat

import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Typeface
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dom.wikiedge.storage.ChatBackgroundStyle
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

// Smooth, liquid-feeling water glyphs only (no jagged '*' or heavy '+' clutter).
private val ASCII_WATER_RAMP = arrayOf("·", ":", "-", "~", "≈", "∘")

/**
 * Lightweight, zero-recomposition bridge letting [ChatScreen] feed real finger touches,
 * finger-drag wakes, and bottom pull-up gestures straight into the ASCII water simulation.
 */
@Stable
class AsciiWaterController {
    internal data class DropCommand(
        val normX: Float,
        val normY: Float,
        val strength: Float,
        val radiusCells: Int,
        val resetsIdle: Boolean,
    )

    internal val pendingDrops = ConcurrentLinkedQueue<DropCommand>()

    @Volatile
    internal var lastTouchElapsedNanos: Long = System.nanoTime()

    fun onFingerDown(normX: Float, normY: Float) {
        lastTouchElapsedNanos = System.nanoTime()
        pendingDrops.offer(
            DropCommand(
                normX = normX.coerceIn(0f, 1f),
                normY = normY.coerceIn(0f, 1f),
                strength = 1.9f,
                radiusCells = 2,
                resetsIdle = true,
            ),
        )
    }

    fun onFingerDrag(
        fromNormX: Float,
        fromNormY: Float,
        toNormX: Float,
        toNormY: Float,
    ) {
        lastTouchElapsedNanos = System.nanoTime()
        val dx = toNormX - fromNormX
        val dy = toNormY - fromNormY
        val dist = hypot(dx, dy)
        val steps = (dist / 0.018f).toInt().coerceIn(1, 8)
        for (i in 1..steps) {
            val t = i.toFloat() / steps
            pendingDrops.offer(
                DropCommand(
                    normX = (fromNormX + dx * t).coerceIn(0f, 1f),
                    normY = (fromNormY + dy * t).coerceIn(0f, 1f),
                    strength = 1.35f,
                    radiusCells = 2,
                    resetsIdle = true,
                ),
            )
        }
    }

    /**
     * Emits an upward-rising water wake from the bottom center as the user pulls up at the end
     * of a chat to start a new conversation.
     */
    fun onPullUpProgress(progress: Float, crossedNotch: Boolean) {
        lastTouchElapsedNanos = System.nanoTime()
        val clamped = progress.coerceIn(0f, 1f)
        val y = (0.90f - clamped * 0.24f).coerceIn(0.60f, 0.92f)
        pendingDrops.offer(
            DropCommand(
                normX = 0.50f,
                normY = y,
                strength = if (crossedNotch) 2.1f else 1.15f,
                radiusCells = 2,
                resetsIdle = true,
            ),
        )
    }

    fun onNewChatSplash() {
        lastTouchElapsedNanos = System.nanoTime()
        pendingDrops.offer(
            DropCommand(
                normX = 0.50f,
                normY = 0.62f,
                strength = 2.4f,
                radiusCells = 3,
                resetsIdle = true,
            ),
        )
    }
}

/**
 * Dispatcher for the user-selectable Chat background style ([ChatBackgroundStyle]).
 */
@Composable
fun ChatAmbientCanvas(
    style: ChatBackgroundStyle,
    isActiveChat: Boolean,
    isAtBottom: Boolean,
    isGenerating: Boolean,
    isAnimating: Boolean,
    pageOffsetProvider: () -> Float,
    waterController: AsciiWaterController,
    modifier: Modifier = Modifier,
) {
    when (style) {
        ChatBackgroundStyle.NONE -> Unit
        ChatBackgroundStyle.ASCII_WATER -> {
            AsciiWaterCanvas(
                isActiveChat = isActiveChat,
                isAtBottom = isAtBottom,
                isGenerating = isGenerating,
                isAnimating = isAnimating,
                controller = waterController,
                modifier = modifier,
            )
        }
        ChatBackgroundStyle.INTERLOCKING_WEAVE -> {
            InterlockingWeaveCanvas(
                isActiveChat = isActiveChat,
                isAnimating = isAnimating,
                pageOffsetProvider = pageOffsetProvider,
                modifier = modifier,
            )
        }
    }
}

/**
 * Slow, meditative, borderless 2D shallow-water wave simulation rendered as fine monospaced
 * ASCII ripples on dark obsidian `#0E1116`.
 *
 * - Uses an off-screen 10-cell absorbing sponge margin on all 4 sides so ripples glide cleanly
 *   off the viewport edges with zero visible box border or wall bounce.
 * - Sub-frame linear interpolation gives silky 120Hz motion at a calm, slow wave speed.
 * - Touching or dragging anywhere trails responsive luminous wakes behind your finger.
 * - After ~10 seconds idle on the home screen, invisible ghost-finger strokes gently glide
 *   across the lower water to organically demonstrate swiping; at the bottom of an active chat,
 *   a soft upward wake hints at pull-up for new chat.
 */
@Composable
private fun AsciiWaterCanvas(
    isActiveChat: Boolean,
    isAtBottom: Boolean,
    isGenerating: Boolean,
    isAnimating: Boolean,
    controller: AsciiWaterController,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current

    val animationsEnabled = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) > 0f
        }.getOrDefault(true)
    }

    val sim = remember { AsciiWaterSimulation() }
    var renderTick by remember { mutableIntStateOf(0) }
    var interpAlpha by remember { mutableFloatStateOf(1f) }

    val flags = remember { WaterLoopFlags() }
    flags.isActiveChat = isActiveChat
    flags.isAtBottom = isAtBottom
    flags.isGenerating = isGenerating

    LaunchedEffect(isAnimating, animationsEnabled, controller) {
        if (!isAnimating || !animationsEnabled) return@LaunchedEffect
        var lastNanos = 0L
        var accumSec = 0f
        // Slow, calm fixed physics tick (22 Hz) with low wave speed c^2 = 0.12 + 120Hz interpolation.
        val fixedDt = 1f / 22f
        while (true) {
            withFrameNanos { frameNanos ->
                if (lastNanos != 0L) {
                    val dt = ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.06f)
                    accumSec += dt
                    while (accumSec >= fixedDt) {
                        sim.advance(
                            dt = fixedDt,
                            controller = controller,
                            nowNanos = frameNanos,
                            isActiveChat = flags.isActiveChat,
                            isAtBottom = flags.isAtBottom,
                            isGenerating = flags.isGenerating,
                        )
                        accumSec -= fixedDt
                    }
                    interpAlpha = (accumSec / fixedDt).coerceIn(0f, 1f)
                    renderTick++
                }
                lastNanos = frameNanos
            }
        }
    }

    val glyphSizePx = with(density) { 10.sp.toPx() }
    val cellPx = with(density) { 9.5.dp.toPx() }
    val paint = remember(glyphSizePx) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = glyphSizePx
            typeface = Typeface.MONOSPACE
        }
    }

    val slateColor = Color(0xFF8C99A8)
    val iceBlue = Color(0xFF7DD3FC)
    val softMint = Color(0xFFA7F3D0)

    Canvas(modifier = modifier) {
        val tick = renderTick
        if (tick < 0 || size.width <= 0f || size.height <= 0f) return@Canvas

        val visCols = (size.width / cellPx).toInt().coerceIn(24, 52)
        val visRows = (size.height / cellPx).toInt().coerceIn(36, 108)
        sim.ensureVisibleSize(visCols, visRows)

        val stepX = size.width / visCols
        val stepY = size.height / visRows
        val halfAscent = glyphSizePx * 0.34f
        val nativeCanvas = drawContext.canvas.nativeCanvas
        val prev = sim.prev
        val curr = sim.curr
        val alphaInterp = interpAlpha
        val pad = AsciiWaterSimulation.SPONGE_PAD
        val totalCols = sim.totalCols
        val activeChat = isActiveChat
        val rampLast = ASCII_WATER_RAMP.size - 1

        for (vr in 0 until visRows) {
            val cy = (vr + 0.5f) * stepY
            val ny = vr.toFloat() / visRows
            val chatScale = if (!activeChat) {
                1.0f
            } else {
                val bottomZone = ((ny - 0.70f) / 0.30f).coerceIn(0f, 1f)
                0.38f + bottomZone * 0.62f
            }
            val rowOff = (vr + pad) * totalCols + pad

            for (vc in 0 until visCols) {
                val idx = rowOff + vc
                val h = prev[idx] + (curr[idx] - prev[idx]) * alphaInterp
                val mag = abs(h)
                if (mag < 0.022f) continue

                val linear = ((mag - 0.022f) / 0.38f).coerceIn(0f, 1f)
                val lvl = sqrt(linear.toDouble()).toFloat()
                val glyphIdx = (lvl * rampLast).toInt().coerceIn(0, rampLast)

                val cx = (vc + 0.5f) * stepX
                val accentTarget = if (vc < visCols / 2) softMint else iceBlue
                val tint = if (lvl > 0.36f) {
                    val blend = ((lvl - 0.36f) / 0.64f).coerceIn(0f, 1f)
                    lerp(slateColor, accentTarget, blend * (if (h > 0f) 0.85f else 0.40f))
                } else {
                    slateColor
                }

                val alpha = ((0.09f + lvl * 0.39f) * chatScale).coerceIn(0.03f, 0.50f)
                paint.color = tint.copy(alpha = alpha).toArgb()
                nativeCanvas.drawText(ASCII_WATER_RAMP[glyphIdx], cx, cy + halfAscent, paint)
            }
        }
    }
}

private class WaterLoopFlags {
    var isActiveChat: Boolean = false
    var isAtBottom: Boolean = true
    var isGenerating: Boolean = false
}

/**
 * Borderless 2D shallow-water wave solver with a 10-cell off-screen absorbing sponge margin
 * on all four sides (eliminates all visible box edges and hard wall reflections) and a calm,
 * slow propagation speed (`c^2 = 0.12`).
 */
private class AsciiWaterSimulation {
    var visCols: Int = 0
        private set
    var visRows: Int = 0
        private set
    var totalCols: Int = 0
        private set
    var totalRows: Int = 0
        private set

    var prev: FloatArray = FloatArray(0)
        private set
    var curr: FloatArray = FloatArray(0)
        private set
    private var next: FloatArray = FloatArray(0)
    private var dampingMap: FloatArray = FloatArray(0)

    private var elapsedSec: Float = 0f
    private var nextRaindropSec: Float = 2.6f
    private var rngState: Int = 0x5A17_9C31

    private var lastGhostX: Float = -1f
    private var lastGhostY: Float = -1f

    fun ensureVisibleSize(newVisCols: Int, newVisRows: Int) {
        if (newVisCols == visCols && newVisRows == visRows && curr.isNotEmpty()) return
        visCols = newVisCols
        visRows = newVisRows
        totalCols = newVisCols + SPONGE_PAD * 2
        totalRows = newVisRows + SPONGE_PAD * 2
        val total = totalCols * totalRows
        prev = FloatArray(total)
        curr = FloatArray(total)
        next = FloatArray(total)
        dampingMap = FloatArray(total)

        // Precompute smooth absorbing sponge ONLY in the off-screen margin (0..SPONGE_PAD-1).
        // Inside the visible screen, damping is a uniform silky 0.978 so no border ever appears.
        for (r in 0 until totalRows) {
            val drOut = max(0, max(SPONGE_PAD - r, r - (totalRows - 1 - SPONGE_PAD)))
            val rowOff = r * totalCols
            for (c in 0 until totalCols) {
                val dcOut = max(0, max(SPONGE_PAD - c, c - (totalCols - 1 - SPONGE_PAD)))
                val outDist = max(drOut, dcOut)
                val t = (outDist.toFloat() / SPONGE_PAD).coerceIn(0f, 1f)
                // Gently ramps from 0.978 inside screen down to 0.72 at the far off-screen edge.
                dampingMap[rowOff + c] = BASE_DAMPING - t * t * 0.26f
            }
        }

        // Single calm opening raindrop so the pond breathes lazily on launch.
        injectDropNorm(0.72f, 0.76f, strength = 1.65f, radius = 2)
    }

    fun advance(
        dt: Float,
        controller: AsciiWaterController,
        nowNanos: Long,
        isActiveChat: Boolean,
        isAtBottom: Boolean,
        isGenerating: Boolean,
    ) {
        if (totalCols < 12 || totalRows < 12) return
        elapsedSec += dt

        // 1. Consume all real user finger drops / drag wakes / pull-up waves
        var userTouchedThisStep = false
        while (true) {
            val cmd = controller.pendingDrops.poll() ?: break
            injectDropNorm(cmd.normX, cmd.normY, cmd.strength, cmd.radiusCells)
            if (cmd.resetsIdle) userTouchedThisStep = true
        }
        if (userTouchedThisStep) {
            lastGhostX = -1f
            lastGhostY = -1f
        }

        // 2. Sparse, meditative ambient raindrops (only 1 slow drop every ~4.5–6.5s on home)
        if (elapsedSec >= nextRaindropSec) {
            val rx = nextRandFloat()
            val ry = nextRandFloat()
            if (!isActiveChat) {
                val nx = 0.12f + rx * 0.76f
                val ny = 0.14f + ry * 0.72f
                injectDropNorm(nx, ny, strength = 1.45f + nextRandFloat() * 0.45f, radius = 2)
                nextRaindropSec = elapsedSec + 4.4f + nextRandFloat() * 2.2f
            } else if (!isGenerating) {
                val nx = 0.14f + rx * 0.72f
                val ny = 0.72f + ry * 0.18f
                injectDropNorm(nx, ny, strength = 1.15f, radius = 2)
                nextRaindropSec = elapsedSec + 8.5f + nextRandFloat() * 3.5f
            } else {
                nextRaindropSec = elapsedSec + 2.5f
            }
        }

        // 3. Idle 10-second ghost-finger gesture wake hints (slow, silky, zero static arrows)
        val idleSec = ((nowNanos - controller.lastTouchElapsedNanos) / 1_000_000_000f).coerceAtLeast(0f)
        if (idleSec >= IDLE_HINT_DELAY_SEC && !isGenerating) {
            val hintTime = idleSec - IDLE_HINT_DELAY_SEC
            if (!isActiveChat) {
                val cycle = hintTime % HOME_HINT_CYCLE_SEC
                when {
                    cycle < 1.65f -> {
                        val p = easeInOut(cycle / 1.65f)
                        val gx = 0.06f + p * 0.36f
                        val gy = 0.78f - sin(p * PI.toFloat()) * 0.02f
                        emitGhostGlide(gx, gy, strength = 1.25f)
                    }
                    cycle in 5.2f..6.85f -> {
                        val p = easeInOut((cycle - 5.2f) / 1.65f)
                        val gx = 0.94f - p * 0.36f
                        val gy = 0.78f - sin(p * PI.toFloat()) * 0.02f
                        emitGhostGlide(gx, gy, strength = 1.25f)
                    }
                    else -> {
                        lastGhostX = -1f
                        lastGhostY = -1f
                    }
                }
            } else if (isAtBottom) {
                val cycle = hintTime % CHAT_HINT_CYCLE_SEC
                if (cycle < 1.45f) {
                    val p = easeInOut(cycle / 1.45f)
                    val gx = 0.50f
                    val gy = 0.88f - p * 0.24f
                    emitGhostGlide(gx, gy, strength = 1.35f)
                } else {
                    lastGhostX = -1f
                    lastGhostY = -1f
                }
            } else {
                lastGhostX = -1f
                lastGhostY = -1f
            }
        } else {
            lastGhostX = -1f
            lastGhostY = -1f
        }

        // 4. Advance slow, smooth 2D wave equation:
        //    next = (2*curr - prev + C2 * laplacian(curr)) * dampingMap[idx]
        //    with C2 = 0.12 (slow, serene propagation — zero manic jitter)
        val c = totalCols
        val rMax = totalRows - 1
        val cMax = c - 1
        val c2 = WAVE_SPEED_SQ

        for (r in 1 until rMax) {
            val rowOff = r * c
            val upOff = rowOff - c
            val dnOff = rowOff + c
            for (x in 1 until cMax) {
                val idx = rowOff + x
                val center = curr[idx]
                val laplacian = curr[idx - 1] + curr[idx + 1] + curr[upOff + x] + curr[dnOff + x] - 4f * center
                val h = (2f * center - prev[idx] + c2 * laplacian) * dampingMap[idx]
                next[idx] = h.coerceIn(-2.4f, 2.4f)
            }
        }

        val tmp = prev
        prev = curr
        curr = next
        next = tmp
    }

    private fun emitGhostGlide(gx: Float, gy: Float, strength: Float) {
        if (lastGhostX < 0f) {
            injectDropNorm(gx, gy, strength = strength * 0.85f, radius = 2)
        } else {
            val dx = gx - lastGhostX
            val dy = gy - lastGhostY
            val dist = hypot(dx, dy)
            val steps = max(1, (dist / 0.02f).toInt().coerceAtMost(4))
            for (i in 1..steps) {
                val t = i.toFloat() / steps
                injectDropNorm(lastGhostX + dx * t, lastGhostY + dy * t, strength = strength, radius = 2)
            }
        }
        lastGhostX = gx
        lastGhostY = gy
    }

    private fun injectDropNorm(normX: Float, normY: Float, strength: Float, radius: Int) {
        if (visCols < 4 || visRows < 4) return
        val cx = SPONGE_PAD + (normX * visCols).toInt().coerceIn(0, visCols - 1)
        val cy = SPONGE_PAD + (normY * visRows).toInt().coerceIn(0, visRows - 1)
        val rSq = (radius + 0.6f) * (radius + 0.6f)
        for (dy in -radius..radius) {
            val py = cy + dy
            if (py <= 1 || py >= totalRows - 2) continue
            val rowOff = py * totalCols
            for (dx in -radius..radius) {
                val px = cx + dx
                if (px <= 1 || px >= totalCols - 2) continue
                val d2 = (dx * dx + dy * dy).toFloat()
                if (d2 <= rSq) {
                    val falloff = 1f - (d2 / (rSq + 0.35f))
                    val smooth = falloff * falloff
                    val delta = strength * smooth
                    val idx = rowOff + px
                    curr[idx] = (curr[idx] + delta).coerceIn(-2.4f, 2.4f)
                    // Matching partial impulse in prev creates a smooth physical wave crest without checkerboard ringing.
                    prev[idx] = (prev[idx] + delta * 0.58f).coerceIn(-2.4f, 2.4f)
                }
            }
        }
    }

    private fun easeInOut(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private fun nextRandFloat(): Float {
        var x = rngState
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        rngState = x
        return ((x ushr 1) and 0x7FFF) / 32767f
    }

    companion object {
        const val SPONGE_PAD = 10
        private const val WAVE_SPEED_SQ = 0.12f
        private const val BASE_DAMPING = 0.978f
        private const val IDLE_HINT_DELAY_SEC = 10.0f
        private const val HOME_HINT_CYCLE_SEC = 14.5f
        private const val CHAT_HINT_CYCLE_SEC = 15.0f
    }
}

/**
 * Optional "Woven Lattice" background style: interlocking 45-degree Truchet ribbon weave
 * with carved negative-space corner cutouts (AGSL RuntimeShader on API 33+, Canvas fallback on API 31–32).
 */
@Composable
private fun InterlockingWeaveCanvas(
    isActiveChat: Boolean,
    isAnimating: Boolean,
    pageOffsetProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current

    val animationsEnabled = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) > 0f
        }.getOrDefault(true)
    }

    val emptyPresence by animateFloatAsState(
        targetValue = if (isActiveChat) 0f else 1f,
        animationSpec = tween(durationMillis = 550),
        label = "ambient_weave_presence",
    )

    var phase by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(isAnimating, animationsEnabled) {
        if (!isAnimating || !animationsEnabled) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                if (lastNanos != 0L) {
                    val dtSec = ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    phase = (phase + dtSec) % 3600f
                }
                lastNanos = frameNanos
            }
        }
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val shaderHolder = remember { createInterlockingWeaveShader() }
        if (shaderHolder != null) {
            AgslInterlockingCanvas(
                holder = shaderHolder,
                densityPx = density.density,
                timeSec = phase,
                emptyPresence = emptyPresence,
                pageOffsetProvider = pageOffsetProvider,
                modifier = modifier,
            )
            return
        }
    }

    FallbackInterlockingCanvas(
        timeSec = phase,
        emptyPresence = emptyPresence,
        pageOffsetProvider = pageOffsetProvider,
        modifier = modifier,
    )
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class WeaveShaderHolder(
    val shader: RuntimeShader,
    val paint: Paint,
)

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun createInterlockingWeaveShader(): WeaveShaderHolder? = runCatching {
    val shader = RuntimeShader(INTERLOCKING_WEAVE_AGSL)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.shader = shader
    }
    WeaveShaderHolder(shader = shader, paint = paint)
}.getOrNull()

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun AgslInterlockingCanvas(
    holder: WeaveShaderHolder,
    densityPx: Float,
    timeSec: Float,
    emptyPresence: Float,
    pageOffsetProvider: () -> Float,
    modifier: Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        val pageOffset = pageOffsetProvider().coerceIn(-1f, 1f)
        holder.shader.setFloatUniform("uResolution", w, h)
        holder.shader.setFloatUniform("uDensity", densityPx)
        holder.shader.setFloatUniform("uTime", timeSec)
        holder.shader.setFloatUniform("uEmptyPresence", emptyPresence)
        holder.shader.setFloatUniform("uPageOffset", pageOffset)

        drawContext.canvas.nativeCanvas.drawRect(0f, 0f, w, h, holder.paint)
    }
}

@Composable
private fun FallbackInterlockingCanvas(
    timeSec: Float,
    emptyPresence: Float,
    pageOffsetProvider: () -> Float,
    modifier: Modifier,
) {
    val cutoutPath = remember { Path() }
    val baseSlate = Color(0xFF8B98A8)
    val accentBlue = Color(0xFF7DD3FC)

    Canvas(
        modifier = modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen),
    ) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        val offset = pageOffsetProvider().coerceIn(-1f, 1f)
        val step = 28.dp.toPx()
        val drift = (timeSec * 8.dp.toPx()) % step
        val parallax = -offset * 22.dp.toPx()

        val diagSpan = w + h
        var pos = -h + drift + (parallax % step)
        var idx = 0
        while (pos < diagSpan) {
            val wave = (sin(idx * 0.65f + timeSec * 1.1f) * 0.5f + 0.5f)
            val alpha = (0.05f + wave * 0.09f) * (0.45f + emptyPresence * 0.55f)
            val color = if (wave > 0.7f) accentBlue.copy(alpha = alpha) else baseSlate.copy(alpha = alpha)
            drawLine(color = color, start = Offset(pos, 0f), end = Offset(pos + h, h), strokeWidth = 1.1.dp.toPx())
            drawLine(color = color, start = Offset(pos + h, 0f), end = Offset(pos, h), strokeWidth = 1.1.dp.toPx())
            pos += step
            idx++
        }

        val anchorY = h - 92.dp.toPx()
        val insetX = 48.dp.toPx()
        drawFallbackCutoutChevrons(
            anchor = Offset(insetX, anchorY),
            pointingLeft = true,
            path = cutoutPath,
            rimColor = accentBlue.copy(alpha = 0.25f + (-offset).coerceIn(0f, 1f) * 0.35f),
        )
        drawFallbackCutoutChevrons(
            anchor = Offset(w - insetX, anchorY),
            pointingLeft = false,
            path = cutoutPath,
            rimColor = accentBlue.copy(alpha = 0.25f + offset.coerceIn(0f, 1f) * 0.35f),
        )
    }
}

private fun DrawScope.drawFallbackCutoutChevrons(
    anchor: Offset,
    pointingLeft: Boolean,
    path: Path,
    rimColor: Color,
) {
    val dir = if (pointingLeft) -1f else 1f
    val spacing = 12.dp.toPx()
    val halfH = 12.dp.toPx()
    val wingW = 10.dp.toPx()

    for (i in 0..1) {
        val cx = anchor.x + dir * ((i - 0.5f) * spacing)
        path.reset()
        path.moveTo(cx - dir * wingW * 0.5f, anchor.y - halfH)
        path.lineTo(cx + dir * wingW * 0.5f, anchor.y)
        path.lineTo(cx - dir * wingW * 0.5f, anchor.y + halfH)
        drawPath(
            path = path,
            color = Color.Black,
            style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Butt, join = StrokeJoin.Miter),
            blendMode = BlendMode.DstOut,
        )
        drawPath(
            path = path,
            color = rimColor,
            style = Stroke(width = 1.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

private val INTERLOCKING_WEAVE_AGSL = """
uniform float2 uResolution;
uniform float uDensity;
uniform float uTime;
uniform float uEmptyPresence;
uniform float uPageOffset;

float hash21(float2 p) {
    p = fract(p * float2(127.1, 311.7));
    p += dot(p, p + 34.53);
    return fract(p.x * p.y);
}

float2 rot45(float2 p) {
    return float2(p.x + p.y, p.y - p.x) * 0.70710678;
}

float sdSegment(float2 p, float2 a, float2 b) {
    float2 pa = p - a;
    float2 ba = b - a;
    float h = clamp(dot(pa, ba) / dot(ba, ba), 0.0, 1.0);
    return length(pa - ba * h);
}

float sdSingleChevron(float2 p, float halfH, float wingW, float halfThick) {
    float2 q = float2(p.x, abs(p.y));
    float d = sdSegment(q, float2(-wingW, halfH), float2(0.0, 0.0));
    return d - halfThick;
}

float sdDoubleChevron(float2 p, float dir, float dp) {
    float2 q = float2(p.x * dir, p.y);
    float halfH = 14.0 * dp;
    float wingW = 12.5 * dp;
    float halfThick = 3.4 * dp;
    float gap = 14.5 * dp;

    float dOuter = sdSingleChevron(q - float2(gap * 0.5, 0.0), halfH, wingW, halfThick);
    float dInner = sdSingleChevron(q + float2(gap * 0.5, 0.0), halfH * 0.86, wingW * 0.86, halfThick * 0.90);
    return min(dOuter, dInner);
}

float3 evalRibbonProfile(float dist, float alongCoord, float aa, float flowPhase) {
    float outerEdge = 0.148;
    float innerEdge = 0.082;

    float outerRail = smoothstep(0.017 + aa, 0.003, abs(dist - outerEdge));
    float innerRail = smoothstep(0.013 + aa, 0.002, abs(dist - innerEdge)) * 0.55;
    float bodyMask = smoothstep(outerEdge + aa, outerEdge - 0.02, dist);
    float bevelShade = (0.35 + 0.65 * smoothstep(0.0, outerEdge, dist)) * bodyMask;

    float hatch = smoothstep(0.55, 0.92, sin(alongCoord * 25.1327 + flowPhase * 0.45));
    float hatchBand = smoothstep(outerEdge - 0.015, innerEdge, dist) * smoothstep(0.02, innerEdge * 0.6, dist);

    float spine = smoothstep(0.024 + aa, 0.003, dist);

    float rails = clamp(outerRail + innerRail + hatch * hatchBand * 0.24, 0.0, 1.0);
    return float3(rails, bevelShade, spine);
}

float4 evalWeaveCell(float2 uv, float aa, float t, float energyField) {
    float2 id = floor(uv);
    float2 gv = fract(uv) - 0.5;
    float h = hash21(id);

    float3 railsFillSpine = float3(0.0);
    float ribbonMask = 0.0;

    if (h < 0.62) {
        float2 g = gv;
        if (h < 0.31) {
            g.x = -g.x;
        }
        float2 cUv = g - sign(g.x + g.y + 0.0001) * 0.5;
        float dist = abs(length(cUv) - 0.5);
        float along = atan(cUv.y, cUv.x) * 0.63661977;
        railsFillSpine = evalRibbonProfile(dist, along, aa, t);
        ribbonMask = smoothstep(0.175 + aa, 0.140, dist);
    } else {
        float distH = abs(gv.y);
        float distV = abs(gv.x);
        float3 profH = evalRibbonProfile(distH, gv.x + 0.5, aa, t);
        float3 profV = evalRibbonProfile(distV, gv.y + 0.5, aa, -t);

        float hMask = smoothstep(0.195 + aa, 0.155, distH);
        float vMask = smoothstep(0.195 + aa, 0.155, distV);

        float hOnTop = mod(id.x + id.y + (h > 0.81 ? 1.0 : 0.0), 2.0);
        if (hOnTop > 0.5) {
            float underShadow = smoothstep(0.155, 0.245, distH);
            float3 under = profV * (0.22 + 0.78 * underShadow);
            railsFillSpine = mix(under, profH, hMask);
        } else {
            float underShadow = smoothstep(0.155, 0.245, distV);
            float3 under = profH * (0.22 + 0.78 * underShadow);
            railsFillSpine = mix(under, profV, vMask);
        }
        ribbonMask = max(
            smoothstep(0.175 + aa, 0.140, distH),
            smoothstep(0.175 + aa, 0.140, distV)
        );
    }

    float2 cornerDist = abs(gv) - 0.5;
    float diamond = abs(cornerDist.x) + abs(cornerDist.y);
    float cornerFiligree = smoothstep(0.015 + aa, 0.002, abs(diamond - 0.165)) * (1.0 - ribbonMask);
    float cornerCore = smoothstep(0.045 + aa, 0.01, diamond) * (1.0 - ribbonMask) * 0.45;

    float extra = (cornerFiligree * 0.55 + cornerCore) * (0.55 + 0.45 * energyField);
    return float4(railsFillSpine.x + extra, railsFillSpine.y, railsFillSpine.z, ribbonMask);
}

half4 main(float2 fragCoord) {
    float2 res = max(uResolution, float2(1.0));
    float dp = max(uDensity, 1.0);
    float2 uvNorm = fragCoord / res;

    float offset = clamp(uPageOffset, -1.0, 1.0);
    float leftPull = clamp(-offset, 0.0, 1.0);
    float rightPull = clamp(offset, 0.0, 1.0);

    // Anchored cleanly above the floating translucent composer pill
    float anchorY = res.y - 96.0 * dp;
    float anchorInset = 48.0 * dp;
    float2 leftAnchor = float2(anchorInset - leftPull * 7.0 * dp, anchorY);
    float2 rightAnchor = float2(res.x - anchorInset + rightPull * 7.0 * dp, anchorY);

    float dLeft = sdDoubleChevron(fragCoord - leftAnchor, -1.0, dp);
    float dRight = sdDoubleChevron(fragCoord - rightAnchor, 1.0, dp);
    float dCutout = min(dLeft, dRight);

    float cellPx = 28.0 * dp;
    float2 shifted = fragCoord - res * 0.5;
    shifted.x += offset * 28.0 * dp;
    float2 weaveUv = rot45(shifted) / cellPx + float2(uTime * 0.036, -uTime * 0.024);
    float aa = 1.25 / cellPx;

    float waveA = sin(weaveUv.x * 1.15 + weaveUv.y * 0.78 - uTime * 0.95);
    float waveB = cos(weaveUv.x * 0.65 - weaveUv.y * 1.28 + uTime * 0.68);
    float waveC = sin((weaveUv.x - weaveUv.y) * 0.85 + uTime * 0.52);
    float energy = clamp((waveA + waveB * 0.8 + waveC * 0.5) * 0.24 + 0.52, 0.0, 1.0);
    float pulseCrest = pow(clamp(sin(weaveUv.x * 0.88 - weaveUv.y * 0.88 - uTime * 1.15) * 0.5 + 0.5, 0.0, 1.0), 3.6);

    float4 weave = evalWeaveCell(weaveUv, aa, uTime, energy);
    float rails = weave.x;
    float bodyFill = weave.y;
    float spine = weave.z;

    float bottomBand = smoothstep(0.52, 0.96, uvNorm.y);
    float sideMargins = pow(abs(uvNorm.x - 0.5) * 2.0, 2.0);
    float emptyFrame = clamp(0.11 + max(bottomBand * 0.92, sideMargins * 0.62), 0.0, 1.0);

    float activeHorizon = smoothstep(res.y - 170.0 * dp, res.y - 60.0 * dp, fragCoord.y);
    float activeSideWhisper = sideMargins * 0.14;
    float activeFrame = max(activeHorizon * 0.86, activeSideWhisper);
    float frameMask = mix(activeFrame, emptyFrame, uEmptyPresence);

    float leftZone = smoothstep(0.45, 0.0, uvNorm.x) * bottomBand;
    float rightZone = smoothstep(0.55, 1.0, uvNorm.x) * bottomBand;
    float pullLift = leftPull * leftZone + rightPull * rightZone;
    float visibility = clamp(frameMask + pullLift * 0.30, 0.0, 1.0);

    float3 slateDim = float3(0.34, 0.40, 0.48);
    float3 slateBright = float3(0.68, 0.75, 0.83);
    float3 iceBlue = float3(0.49, 0.83, 0.99);
    float3 softMint = float3(0.65, 0.95, 0.82);

    float3 sideAccent = mix(softMint, iceBlue, smoothstep(0.20, 0.80, uvNorm.x));

    float3 baseRibbonCol = mix(slateDim, slateBright, energy * 0.72 + 0.16);
    float3 filamentCol = mix(slateBright, sideAccent, 0.55 + pulseCrest * 0.45);

    float railAlpha = rails * (0.18 + energy * 0.17 + bottomBand * 0.11);
    float bodyAlpha = bodyFill * (0.065 + bottomBand * 0.06);
    float spineAlpha = spine * (0.08 + pulseCrest * 0.28 + pullLift * 0.28);

    float3 weaveCol = baseRibbonCol * (railAlpha + bodyAlpha) + filamentCol * spineAlpha;
    float weaveAlpha = clamp((railAlpha + bodyAlpha + spineAlpha) * visibility, 0.0, 0.80);

    float cutoutEdgeAA = 1.15;
    float outsideCutout = smoothstep(-cutoutEdgeAA, cutoutEdgeAA, dCutout);

    float rimPrimary = smoothstep(1.85 * dp, 0.0, abs(dCutout - 0.7 * dp)) * outsideCutout;
    float rimOuterEcho = smoothstep(1.2 * dp, 0.0, abs(dCutout - 3.6 * dp)) * outsideCutout * 0.28;

    float leftPulse = 0.5 + 0.5 * sin(uTime * 1.85 - (fragCoord.x - leftAnchor.x) * (0.085 / dp));
    float rightPulse = 0.5 + 0.5 * sin(uTime * 1.85 + (fragCoord.x - rightAnchor.x) * (0.085 / dp));
    float rimPulse = dLeft < dRight ? leftPulse : rightPulse;
    float activePull = dLeft < dRight ? leftPull : rightPull;
    float3 rimAccent = dLeft < dRight ? mix(slateBright, softMint, 0.28 + activePull * 0.72)
                                      : mix(slateBright, iceBlue, 0.28 + activePull * 0.72);

    float rimAlpha = clamp((rimPrimary + rimOuterEcho) * (0.34 + rimPulse * 0.20 + activePull * 0.42), 0.0, 0.90);
    float3 finalCol = (weaveCol * visibility * outsideCutout) + (rimAccent * rimAlpha);
    float finalAlpha = clamp(weaveAlpha * outsideCutout + rimAlpha, 0.0, 0.94);

    return half4(half3(finalCol), half(finalAlpha));
}
""".trimIndent()

/*
    LibrePods - AirPods liberated from Apple’s ecosystem
    Copyright (C) 2025 LibrePods contributors

    Liquid Glass shaders & optics ported from MeeTube (GlassView / NavLens / GlassSwitch / GlassSlider)
    and Kyant0/backdrop v2.0.0 (Copyright 2025 Kyant, Apache License 2.0).

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    any later version.
*/

package me.kavishdevar.librepods.presentation.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RuntimeShader
import android.os.Build
import android.os.PowerManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Whether real MeeTube/iOS-26 Liquid Glass is enabled.
 */
val LocalLiquidGlassEnabled = compositionLocalOf { true }

/**
 * Reduced-effects fallback flag (Android Battery Saver mode).
 */
val LocalLiquidGlassReduced = compositionLocalOf { false }

/**
 * Live page GPU backdrop captured from the scrolling screen content for floating bars / buttons.
 * Strict Source -> Consumer split: only floating siblings OUTSIDE the scroll container sample this.
 */
val LocalLiquidGlassBackdrop = compositionLocalOf<LayerBackdrop?> { null }

/**
 * Exact rounded-rect SDF + analytic gradient from MeeTube GlassView.java (Kyant0/backdrop Apache-2.0).
 */
private const val MEETUBE_ROUNDED_RECT_SDF = """
float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    float outside = length(max(cornerCoord, 0.0)) - radius;
    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
    return outside + inside;
}
float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
        return sign(coord) * normalize(max(cornerCoord, 0.0) + float2(0.0001));
    } else {
        float gradX = step(cornerCoord.y, cornerCoord.x);
        return sign(coord) * float2(gradX, 1.0 - gradX);
    }
}
"""

/**
 * Exact directional 45-degree specular rim shader from MeeTube GlassView.HIGHLIGHT_AGSL.
 * Symmetric abs(dot(grad, normal(45°))) lights BOTH top-left and bottom-right curved corners
 * cleanly like real curved glass when stroked with BlendMode.Plus.
 */
private const val MEETUBE_HIGHLIGHT_AGSL = """
uniform float2 size;
uniform float radius;
uniform float4 color;
uniform float angle;
uniform float falloff;
""" + MEETUBE_ROUNDED_RECT_SDF + """
half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = coord - halfSize;
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
    float2 normal = float2(cos(angle), sin(angle));
    float d = dot(grad, normal);
    float intensity = pow(abs(d), falloff);
    float a = clamp(color.a * intensity, 0.0, 1.0);
    return half4(color.rgb * a, a);
}
"""

/**
 * Exact 96x96 monochrome noise grain cache from MeeTube GlassView.noise() (seed 7, alpha 10/255 ≈ 3.9%).
 * Allocated once per process — zero per-frame allocations.
 */
internal object MeeTubeNoiseCache {
    private const val SIZE = 96

    val grainBrush: ShaderBrush by lazy {
        val pixels = IntArray(SIZE * SIZE)
        val random = Random(7L)
        for (i in pixels.indices) {
            val v = random.nextInt(256)
            // Alpha 10 (~3.9% subtle film grain per MeeTube GlassView.NOISE_ALPHA)
            pixels[i] = (10 shl 24) or (v shl 16) or (v shl 8) or v
        }
        val bmp = Bitmap.createBitmap(pixels, SIZE, SIZE, Bitmap.Config.ARGB_8888)
        ShaderBrush(ImageShader(bmp.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
    }
}

fun Context.isBatterySaverActive(): Boolean {
    return try {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isPowerSaveMode == true
    } catch (_: Throwable) {
        false
    }
}

/**
 * Pure Kotlin math helpers for Liquid Glass optics & MeeTube spring/jelly physics.
 */
object LiquidGlassMath {
    /**
     * MeeTube GlassView / NavLens rule: skip lens refraction on tiny controls <= 40dp or Battery Saver.
     */
    fun shouldApplyRefractionLens(
        minDimensionPx: Float,
        minLensThresholdPx: Float,
        requestedLens: Boolean,
        reducedEffects: Boolean
    ): Boolean {
        if (!requestedLens || reducedEffects) return false
        return minDimensionPx > minLensThresholdPx
    }

    /**
     * Exact MeeTube NavLens bend clamp:
     * "Past ~60% of the way to its middle the bend smears the whole lens: never deeper than that."
     */
    fun clampRefractionDepth(requestedPx: Float, widthPx: Float, heightPx: Float): Float {
        val maxBend = 0.6f * (min(widthPx, heightPx) * 0.5f)
        return requestedPx.coerceIn(0f, maxBend.coerceAtLeast(0f))
    }

    /**
     * Exact MeeTube NavLens jelly wobble function: damped sinusoidal jiggle on tab switch.
     */
    fun barWobble(t: Float): Float {
        if (t <= 0f || t >= 1f) return 0f
        return (kotlin.math.exp(-4.2 * t) * sin(2.0 * PI * 2.25 * t)).toFloat()
    }

    /**
     * Exact MeeTube GlassSwitch rubber-banding when dragged past [0, 1].
     */
    fun rubberband(raw: Float): Float {
        if (raw in 0f..1f) return raw
        val over = if (raw < 0f) raw else raw - 1f
        val eased = 0.35f * kotlin.math.sign(over) * (1f - 1f / (kotlin.math.abs(over) * 0.6f + 1f))
        return if (raw < 0f) eased else 1f + eased
    }

    /**
     * Computes periodic orb coordinates in [0, 1] (retained for compatibility).
     */
    fun orbCenterFraction(
        phase: Float,
        baseX: Float,
        baseY: Float,
        ampX: Float,
        ampY: Float,
        freqX: Float = 1f,
        freqY: Float = 1f
    ): Pair<Float, Float> {
        val angle = phase * 2.0 * PI
        val x = (baseX + ampX * sin(angle * freqX)).toFloat().coerceIn(0f, 1f)
        val y = (baseY + ampY * cos(angle * freqY)).toFloat().coerceIn(0f, 1f)
        return x to y
    }
}

/**
 * Draws MeeTube's exact 45-degree additive specular rim along a rounded rectangle.
 * Shader is compiled ONCE and reused across frames.
 */
internal fun DrawScope.drawMeeTubeSpecularRim(
    shader: RuntimeShader?,
    shaderBrush: ShaderBrush?,
    cornerRadiusPx: Float,
    strokeWidthPx: Float,
    rimColor: Color,
    falloff: Float = 1.15f,
    additive: Boolean = true
) {
    val halfStroke = strokeWidthPx * 0.5f
    val insetSize = Size(
        (size.width - strokeWidthPx).coerceAtLeast(0f),
        (size.height - strokeWidthPx).coerceAtLeast(0f)
    )
    val clampedRadius = min(cornerRadiusPx, min(size.width, size.height) * 0.5f)
    val blend = if (additive) BlendMode.Plus else BlendMode.SrcOver

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null && shaderBrush != null) {
        shader.setFloatUniform("size", size.width, size.height)
        shader.setFloatUniform("radius", clampedRadius)
        shader.setFloatUniform("color", rimColor.red, rimColor.green, rimColor.blue, rimColor.alpha)
        shader.setFloatUniform("angle", (PI / 4.0).toFloat()) // 45 degrees
        shader.setFloatUniform("falloff", falloff)
        drawRoundRect(
            brush = shaderBrush,
            topLeft = Offset(halfStroke, halfStroke),
            size = insetSize,
            cornerRadius = CornerRadius(clampedRadius, clampedRadius),
            style = Stroke(width = strokeWidthPx),
            blendMode = blend
        )
    } else {
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(
                    rimColor,
                    rimColor.copy(alpha = rimColor.alpha * 0.18f),
                    rimColor.copy(alpha = rimColor.alpha * 0.65f)
                )
            ),
            topLeft = Offset(halfStroke, halfStroke),
            size = insetSize,
            cornerRadius = CornerRadius(clampedRadius, clampedRadius),
            style = Stroke(width = strokeWidthPx),
            blendMode = blend
        )
    }
}

@Composable
internal fun rememberMeeTubeRimShader(): Pair<RuntimeShader?, ShaderBrush?> {
    val shader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(MEETUBE_HIGHLIGHT_AGSL) }.getOrNull()
        } else {
            null
        }
    }
    val brush = remember(shader) { shader?.let { ShaderBrush(it) } }
    return shader to brush
}

/**
 * Clean AMOLED glass card surface: pure dark obsidian (#141416) / crisp white light surface
 * edged with MeeTube's exact 45° additive HIGHLIGHT_AGSL specular corner rim.
 * Zero muddy blur or fuzzy colored blobs!
 */
fun Modifier.liquidGlassSurface(
    cornerRadius: Dp = 28.dp,
    shape: Shape = RoundedCornerShape(cornerRadius),
    blurRadius: Dp = 0.dp,
    enableLens: Boolean = false,
    refractionHeight: Dp = 16.dp,
    refractionAmount: Dp = 24.dp,
    enableGrain: Boolean = false,
    tintColor: Color? = null,
    backdropOverride: Backdrop? = null
): Modifier = composed {
    val enabled = LocalLiquidGlassEnabled.current
    val reduced = LocalLiquidGlassReduced.current
    val isDark = isSystemInDarkTheme()

    if (!enabled) return@composed this

    // If an explicit live sibling backdrop is passed (e.g., floating nav bar over scrolling page),
    // render full MeeTube GlassView 3-stage pipeline!
    if (backdropOverride != null && !reduced) {
        val (rimShader, rimBrush) = rememberMeeTubeRimShader()
        val resolvedTint = tintColor ?: if (isDark) Color(0x66121212) else Color(0xD9F2F2F4)
        val rimColor = if (isDark) Color(0x99FFFFFF) else Color(0xCCFFFFFF)
        val grainBrush = if (enableGrain) MeeTubeNoiseCache.grainBrush else null

        return@composed this.drawBackdrop(
            backdrop = backdropOverride,
            shape = { shape },
            effects = {
                vibrancy()
                if (blurRadius > 0.dp) {
                    blur(blurRadius.toPx())
                }
                if (LiquidGlassMath.shouldApplyRefractionLens(
                        minDimensionPx = size.minDimension,
                        minLensThresholdPx = 40.dp.toPx(),
                        requestedLens = enableLens,
                        reducedEffects = false
                    )
                ) {
                    val bend = LiquidGlassMath.clampRefractionDepth(
                        refractionHeight.toPx(),
                        size.width,
                        size.height
                    )
                    lens(
                        refractionHeight = bend,
                        refractionAmount = refractionAmount.toPx(),
                        depthEffect = true,
                        chromaticAberration = true
                    )
                }
            },
            highlight = { Highlight.Ambient.copy(alpha = 0f) },
            shadow = {
                Shadow(
                    radius = 12.dp,
                    color = Color.Black.copy(alpha = if (isDark) 0.45f else 0.12f)
                )
            },
            onDrawSurface = {
                drawRect(resolvedTint)
                if (grainBrush != null) {
                    drawRect(grainBrush)
                }
            },
            onDrawFront = {
                drawMeeTubeSpecularRim(
                    shader = rimShader,
                    shaderBrush = rimBrush,
                    cornerRadiusPx = cornerRadius.toPx(),
                    strokeWidthPx = 1.15.dp.toPx(),
                    rimColor = rimColor,
                    falloff = 1.1f,
                    additive = isDark
                )
            }
        )
    }

    // Sleek AMOLED card container with MeeTube's crisp 45° additive glass rim (no muddy backdrop soup!)
    val (rimShader, rimBrush) = rememberMeeTubeRimShader()
    val cardFill = tintColor ?: if (isDark) Color(0xFF141416) else Color(0xFFFFFFFF)
    val rimColor = if (isDark) Color(0x66FFFFFF) else Color(0x24000000)

    this
        .clip(shape)
        .background(cardFill, shape)
        .drawWithContent {
            drawContent()
            if (!reduced) {
                drawMeeTubeSpecularRim(
                    shader = rimShader,
                    shaderBrush = rimBrush,
                    cornerRadiusPx = cornerRadius.toPx(),
                    strokeWidthPx = 1.dp.toPx(),
                    rimColor = rimColor,
                    falloff = 1.25f,
                    additive = isDark
                )
            }
        }
        .then(
            if (reduced) {
                Modifier.border(0.75.dp, rimColor.copy(alpha = 0.35f), shape)
            } else Modifier
        )
}

/**
 * Exact MeeTube NavLens / iOS-26 Crystal-Clear Refractive Liquid Glass Lens modifier!
 * Placed ON TOP of content captured by [backdrop] (icons, labels, switch/slider tracks):
 * - ZERO blur (crystal-clear interior)
 * - Optical magnification (`magnify`, e.g. 1.08x..1.14x)
 * - Intense 7-band rainbow chromatic dispersion & depth bulge around curved edges
 * - Razor-sharp MeeTube HIGHLIGHT_AGSL 45° additive white specular bevel rim
 */
fun Modifier.meeTubeLiquidLens(
    backdrop: Backdrop,
    cornerRadius: Dp = 28.dp,
    shape: Shape = RoundedCornerShape(cornerRadius),
    refractionHeight: Dp = 16.dp,
    refractionAmount: Dp = 28.dp,
    magnify: Float = 1.08f,
    frostAlpha: Float = 0.06f,
    rimAlpha: Float = 0.85f,
    blurRadius: Dp = 0.dp,
    enableLens: Boolean = true
): Modifier = composed {
    val reduced = LocalLiquidGlassReduced.current
    val isDark = isSystemInDarkTheme()
    val (rimShader, rimBrush) = rememberMeeTubeRimShader()

    if (reduced || !enableLens) {
        val fallbackColor = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)
        return@composed this
            .clip(shape)
            .background(fallbackColor, shape)
            .border(1.dp, Color.White.copy(alpha = 0.45f), shape)
    }

    val tint = if (isDark) {
        Color.White.copy(alpha = frostAlpha.coerceIn(0f, 0.35f))
    } else {
        Color.Black.copy(alpha = (frostAlpha * 0.5f).coerceIn(0f, 0.2f))
    }
    val rimColor = Color.White.copy(alpha = rimAlpha.coerceIn(0f, 1f))

    this.drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        onDrawBackdrop = { drawBackdropContent ->
            if (magnify != 1f) {
                scale(magnify) {
                    drawBackdropContent()
                }
            } else {
                drawBackdropContent()
            }
        },
        effects = {
            if (blurRadius > 0.dp) {
                blur(blurRadius.toPx())
            }
            val bend = LiquidGlassMath.clampRefractionDepth(
                refractionHeight.toPx(),
                size.width,
                size.height
            )
            if (bend > 0.5f) {
                lens(
                    refractionHeight = bend,
                    refractionAmount = refractionAmount.toPx(),
                    depthEffect = true,
                    chromaticAberration = true
                )
            }
        },
        highlight = { Highlight.Ambient.copy(alpha = 0f) },
        shadow = {
            Shadow(
                radius = 10.dp,
                color = Color.Black.copy(alpha = if (isDark) 0.45f else 0.16f)
            )
        },
        innerShadow = {
            InnerShadow(
                radius = 1.dp,
                color = Color.White.copy(alpha = if (isDark) 0.14f else 0.35f)
            )
        },
        onDrawSurface = {
            if (frostAlpha > 0f) {
                drawRect(tint)
            }
        },
        onDrawFront = {
            drawMeeTubeSpecularRim(
                shader = rimShader,
                shaderBrush = rimBrush,
                cornerRadiusPx = cornerRadius.toPx(),
                strokeWidthPx = 1.35.dp.toPx(),
                rimColor = rimColor,
                falloff = 0.95f,
                additive = true
            )
        }
    )
}

/**
 * Convenience preset for floating glass pills (badges, status pills) with clean AMOLED glass rim.
 */
fun Modifier.liquidGlassPill(
    cornerRadius: Dp = 28.dp,
    shape: Shape = RoundedCornerShape(cornerRadius),
    tintColor: Color? = null,
    backdropOverride: Backdrop? = null
): Modifier = liquidGlassSurface(
    cornerRadius = cornerRadius,
    shape = shape,
    blurRadius = 8.dp,
    enableLens = backdropOverride != null,
    refractionHeight = 16.dp,
    refractionAmount = 22.dp,
    enableGrain = backdropOverride != null,
    tintColor = tintColor,
    backdropOverride = backdropOverride
)

@Composable
fun rememberIsBatterySaverActive(): Boolean {
    val context = LocalContext.current
    return remember(context) { context.isBatterySaverActive() }
}

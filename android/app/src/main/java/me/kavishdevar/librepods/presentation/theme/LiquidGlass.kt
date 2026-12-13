/*
    LibrePods - AirPods liberated from Apple’s ecosystem
    Copyright (C) 2025 LibrePods contributors

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/

package me.kavishdevar.librepods.presentation.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RuntimeShader
import android.os.Build
import android.os.PowerManager
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Whether real Liquid Glass (backdrop vibrancy + blur + AGSL lens & specular rim) is enabled.
 */
val LocalLiquidGlassEnabled = compositionLocalOf { true }

/**
 * Reduced-effects fallback flag (e.g., Android Battery Saver mode).
 */
val LocalLiquidGlassReduced = compositionLocalOf { false }

/**
 * Live ambient GPU backdrop captured from [LiquidGlassAmbientCanvas] at the scaffold root.
 * Glass cards inside scrolling content sample ONLY this sibling backdrop (never their own parent)
 * to preserve strict Source -> Consumer separation without recursive drawing.
 */
val LocalLiquidGlassBackdrop = compositionLocalOf<LayerBackdrop?> { null }

/**
 * AGSL 45-degree directional specular rim shader for rounded-rectangle Liquid Glass surfaces.
 * Compiled ONCE per composable instance; only lightweight float uniforms update on draw.
 * Returns premultiplied half4 output required by Skia/AGSL.
 */
private const val SPECULAR_RIM_AGSL = """
uniform float2 size;
uniform float radius;
uniform float strokeWidth;
uniform float4 topColor;
uniform float4 bottomColor;

float sdRoundedRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

float2 gradSdRoundedRect(float2 p, float2 b, float r) {
    float eps = 0.75;
    float dx = sdRoundedRect(p + float2(eps, 0.0), b, r) - sdRoundedRect(p - float2(eps, 0.0), b, r);
    float dy = sdRoundedRect(p + float2(0.0, eps), b, r) - sdRoundedRect(p - float2(0.0, eps), b, r);
    float2 g = float2(dx, dy);
    float len = max(length(g), 0.0001);
    return g / len;
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float r = clamp(radius, 0.0, min(halfSize.x, halfSize.y));
    float2 p = coord - halfSize;

    float dist = sdRoundedRect(p, halfSize, r);

    // Crisp 1dp inner rim band just inside the rounded-rect boundary (dist in [-strokeWidth, 0])
    float innerEdge = smoothstep(-strokeWidth * 1.45, -strokeWidth * 0.25, dist);
    float outerClip = 1.0 - smoothstep(-0.35, 0.55, dist);
    float rimMask = innerEdge * outerClip;

    if (rimMask <= 0.001) {
        return half4(0.0);
    }

    // 45-degree top-left key light normal dot product
    float2 n = gradSdRoundedRect(p, halfSize, r);
    float2 lightDir = float2(-0.70710678, -0.70710678);
    float directional = dot(n, lightDir);

    float topFactor = pow(clamp(directional * 0.65 + 0.52, 0.0, 1.0), 1.6);
    float bottomFactor = pow(clamp(-directional * 0.6 + 0.35, 0.0, 1.0), 2.0);

    float4 mixed = topColor * topFactor + bottomColor * bottomFactor;
    float alpha = clamp(mixed.a * rimMask, 0.0, 1.0);
    return half4(mixed.rgb * alpha, alpha);
}
"""

/**
 * Globally cached tiny 64x64 monochrome grain pattern (~3.9% opacity per MeeTube Liquid Glass spec).
 * Allocated lazily once for the lifetime of the process — zero per-frame bitmap allocation.
 */
private object LiquidGlassGrainCache {
    private const val TILE_SIZE = 64

    val grainBrush: ShaderBrush by lazy {
        val pixels = IntArray(TILE_SIZE * TILE_SIZE)
        var seed = 0x5A17C3E9
        for (i in pixels.indices) {
            // Fast deterministic xorshift32
            seed = seed xor (seed shl 13)
            seed = seed xor (seed ushr 17)
            seed = seed xor (seed shl 5)
            val luma = seed and 0xFF
            // ~10/255 (~3.9%) monochrome grain
            val alpha = 10
            pixels[i] = (alpha shl 24) or (luma shl 16) or (luma shl 8) or luma
        }
        val bmp = Bitmap.createBitmap(pixels, TILE_SIZE, TILE_SIZE, Bitmap.Config.ARGB_8888)
        val imageBitmap: ImageBitmap = bmp.asImageBitmap()
        ShaderBrush(ImageShader(imageBitmap, TileMode.Repeated, TileMode.Repeated))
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
 * Pure Kotlin helper for testing/computing ambient mesh orb coordinates along smooth Lissajous orbits.
 */
object LiquidGlassMath {
    fun orbCenterFraction(phase: Float, baseX: Float, baseY: Float, ampX: Float, ampY: Float, freqX: Float = 1f, freqY: Float = 1f): Pair<Float, Float> {
        val angle = phase * 2.0 * PI
        val x = (baseX + ampX * sin(angle * freqX)).toFloat().coerceIn(0f, 1f)
        val y = (baseY + ampY * cos(angle * freqY)).toFloat().coerceIn(0f, 1f)
        return x to y
    }

    /**
     * Skip refraction lens on tiny circular controls <= 40dp (per Android Liquid Glass spec).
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
}

/**
 * Luminous living ambient backdrop mesh rendered behind the entire app inside `layerBackdrop`.
 * Gives real Liquid Glass cards rich color gradients to sample, saturate (vibrancy), blur, and refract
 * instead of blurring empty flat black.
 */
@Composable
fun LiquidGlassAmbientCanvas(
    modifier: Modifier = Modifier,
    isDarkTheme: Boolean = isSystemInDarkTheme(),
    reducedEffects: Boolean = LocalLiquidGlassReduced.current
) {
    val phase = if (reducedEffects) {
        0.18f
    } else {
        val transition = rememberInfiniteTransition(label = "liquid_glass_ambient")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 22_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "ambient_phase"
        ).value
    }

    val baseColor = if (isDarkTheme) Color(0xFF050812) else Color(0xFFEDF2FA)
    val orb1Color = if (isDarkTheme) Color(0xFF0A84FF).copy(alpha = 0.34f) else Color(0xFF4FA8FF).copy(alpha = 0.38f)
    val orb2Color = if (isDarkTheme) Color(0xFF5E5CE6).copy(alpha = 0.30f) else Color(0xFF9C7CF6).copy(alpha = 0.32f)
    val orb3Color = if (isDarkTheme) Color(0xFF2AD1C9).copy(alpha = 0.24f) else Color(0xFF4DD0E1).copy(alpha = 0.30f)
    val orb4Color = if (isDarkTheme) Color(0xFF1D4ED8).copy(alpha = 0.22f) else Color(0xFF81D4FA).copy(alpha = 0.28f)

    Canvas(
        modifier = modifier.background(baseColor)
    ) {
        val w = size.width
        val h = size.height
        val minDim = min(w, h)

        val (x1, y1) = LiquidGlassMath.orbCenterFraction(phase, 0.22f, 0.16f, 0.12f, 0.08f, 1f, 1f)
        val (x2, y2) = LiquidGlassMath.orbCenterFraction(phase, 0.82f, 0.34f, 0.10f, 0.11f, 1f, 2f)
        val (x3, y3) = LiquidGlassMath.orbCenterFraction(phase, 0.30f, 0.72f, 0.14f, 0.09f, 2f, 1f)
        val (x4, y4) = LiquidGlassMath.orbCenterFraction(phase, 0.78f, 0.84f, 0.10f, 0.07f, 1f, 1f)

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(orb1Color, Color.Transparent),
                center = Offset(w * x1, h * y1),
                radius = minDim * 0.92f
            ),
            radius = minDim * 0.92f,
            center = Offset(w * x1, h * y1)
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(orb2Color, Color.Transparent),
                center = Offset(w * x2, h * y2),
                radius = minDim * 0.88f
            ),
            radius = minDim * 0.88f,
            center = Offset(w * x2, h * y2)
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(orb3Color, Color.Transparent),
                center = Offset(w * x3, h * y3),
                radius = minDim * 0.85f
            ),
            radius = minDim * 0.85f,
            center = Offset(w * x3, h * y3)
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(orb4Color, Color.Transparent),
                center = Offset(w * x4, h * y4),
                radius = minDim * 0.78f
            ),
            radius = minDim * 0.78f,
            center = Offset(w * x4, h * y4)
        )
    }
}

/**
 * 3-Stage MeeTube Liquid Glass modifier for frosted cards & containers:
 * 1. Vibrancy saturation boost + GPU backdrop blur (default 24dp for frosted cards, 8dp for lens pills)
 * 2. Optional AGSL rounded-rect edge refraction + 7-band chromatic dispersion (skipped on <=40dp controls)
 * 3. Translucent tint + optional subtle monochrome grain + compiled-once 45° AGSL specular rim highlight
 */
fun Modifier.liquidGlassSurface(
    cornerRadius: Dp = 28.dp,
    shape: Shape = RoundedCornerShape(cornerRadius),
    blurRadius: Dp = 24.dp,
    enableLens: Boolean = false,
    refractionHeight: Dp = 18.dp,
    refractionAmount: Dp = 22.dp,
    enableGrain: Boolean = false,
    tintColor: Color? = null,
    backdropOverride: Backdrop? = null
): Modifier = composed {
    val enabled = LocalLiquidGlassEnabled.current
    val reduced = LocalLiquidGlassReduced.current
    val backdrop = backdropOverride ?: LocalLiquidGlassBackdrop.current
    val isDark = isSystemInDarkTheme()

    val resolvedTint = tintColor ?: if (isDark) {
        if (enableLens) Color(0x66121622) else Color(0x7A131826)
    } else {
        if (enableLens) Color(0xB8FFFFFF) else Color(0xC8F4F7FC)
    }

    val fallbackTint = tintColor?.copy(alpha = 0.92f) ?: if (isDark) {
        Color(0xEB161B28)
    } else {
        Color(0xEBF4F7FC)
    }

    val rimBrushFallback = remember(isDark) {
        Brush.linearGradient(
            colors = if (isDark) {
                listOf(
                    Color.White.copy(alpha = 0.36f),
                    Color.White.copy(alpha = 0.08f),
                    Color(0xFF7CC4FF).copy(alpha = 0.16f)
                )
            } else {
                listOf(
                    Color.White.copy(alpha = 0.92f),
                    Color.White.copy(alpha = 0.35f),
                    Color(0xFF0A84FF).copy(alpha = 0.18f)
                )
            }
        )
    }

    if (!enabled) {
        return@composed this
    }

    // Battery saver / missing backdrop fallback: high-contrast translucent tint + 1dp hairline rim
    if (reduced || backdrop == null) {
        return@composed this
            .clip(shape)
            .background(fallbackTint, shape)
            .border(width = 1.dp, brush = rimBrushFallback, shape = shape)
    }

    // Compile AGSL specular rim shader ONCE per composable instance
    val rimShader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(SPECULAR_RIM_AGSL) }.getOrNull()
        } else {
            null
        }
    }
    val rimShaderBrush = remember(rimShader) { rimShader?.let { ShaderBrush(it) } }
    val grainBrush = if (enableGrain) LiquidGlassGrainCache.grainBrush else null

    val topRim = if (isDark) Color(1f, 1f, 1f, 0.44f) else Color(1f, 1f, 1f, 0.95f)
    val bottomRim = if (isDark) Color(0.50f, 0.78f, 1f, 0.22f) else Color(0.05f, 0.48f, 1f, 0.22f)

    this.drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            blur(blurRadius.toPx())
            if (LiquidGlassMath.shouldApplyRefractionLens(
                    minDimensionPx = size.minDimension,
                    minLensThresholdPx = 40.dp.toPx(),
                    requestedLens = enableLens,
                    reducedEffects = false
                )
            ) {
                lens(
                    refractionHeight = refractionHeight.toPx(),
                    refractionAmount = refractionAmount.toPx(),
                    depthEffect = true,
                    chromaticAberration = true
                )
            }
        },
        highlight = { Highlight.Ambient.copy(alpha = 0f) },
        shadow = {
            Shadow(
                radius = if (enableLens) 12.dp else 8.dp,
                color = Color.Black.copy(alpha = if (isDark) 0.28f else 0.08f)
            )
        },
        innerShadow = {
            InnerShadow(
                radius = 1.5.dp,
                color = if (isDark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.45f)
            )
        },
        onDrawSurface = {
            drawRect(resolvedTint)
            if (grainBrush != null) {
                drawRect(grainBrush)
            }
        },
        onDrawFront = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && rimShader != null && rimShaderBrush != null) {
                rimShader.setFloatUniform("size", size.width, size.height)
                rimShader.setFloatUniform("radius", cornerRadius.toPx())
                rimShader.setFloatUniform("strokeWidth", 1.25.dp.toPx())
                rimShader.setFloatUniform("topColor", topRim.red, topRim.green, topRim.blue, topRim.alpha)
                rimShader.setFloatUniform("bottomColor", bottomRim.red, bottomRim.green, bottomRim.blue, bottomRim.alpha)
                drawRect(rimShaderBrush)
            }
        }
    )
}

/**
 * Convenience preset for prominent floating Liquid Glass pills (8dp blur + AGSL lens refraction + grain).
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
    enableLens = true,
    refractionHeight = 20.dp,
    refractionAmount = 24.dp,
    enableGrain = true,
    tintColor = tintColor,
    backdropOverride = backdropOverride
)

/**
 * Convenience helper to query Battery Saver mode inside Compose.
 */
@Composable
fun rememberIsBatterySaverActive(): Boolean {
    val context = LocalContext.current
    return remember(context) { context.isBatterySaverActive() }
}

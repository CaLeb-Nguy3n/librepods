/*
    LibrePods - AirPods liberated from Apple’s ecosystem
    Copyright (C) 2025 LibrePods contributors

    Floating Liquid Glass Bottom Navigation Bar & NavLens ported from MeeTube
    (GlassView / NavLens / GlassNavBar / NavBloom) and Kyant0/backdrop.
*/

package me.kavishdevar.librepods.presentation.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.presentation.theme.LiquidGlassMath
import me.kavishdevar.librepods.presentation.theme.LocalLiquidGlassReduced
import me.kavishdevar.librepods.presentation.theme.liquidGlassSurface
import me.kavishdevar.librepods.presentation.theme.meeTubeLiquidLens
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh

data class LiquidNavTab(
    val id: String,
    val labelRes: Int,
    val drawableRes: Int? = null,
    val imageVector: ImageVector? = null
)

val DefaultLiquidNavTabs = listOf(
    LiquidNavTab(id = "home", labelRes = R.string.nav_tab_earbuds, drawableRes = R.drawable.airpods),
    LiquidNavTab(id = "audio", labelRes = R.string.nav_tab_audio, drawableRes = R.drawable.settings_voice),
    LiquidNavTab(id = "debugger", labelRes = R.string.nav_tab_debugger, imageVector = Icons.Default.Build),
    LiquidNavTab(id = "settings", labelRes = R.string.nav_tab_settings, imageVector = Icons.Default.Settings)
)

/**
 * MeeTube-exact Floating Liquid Glass Bottom Navigation Bar with interactive crystal-clear
 * refractive NavLens + 7-band chromatic dispersion + jelly stretch + bar jiggle.
 */
@Composable
fun MeeTubeLiquidGlassNavBar(
    tabs: List<LiquidNavTab>,
    selectedIndex: Int,
    onSelectTab: (Int) -> Unit,
    pageBackdrop: LayerBackdrop?,
    modifier: Modifier = Modifier
) {
    if (tabs.isEmpty()) return
    val isDark = isSystemInDarkTheme()
    val reduced = LocalLiquidGlassReduced.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val barBackdrop = rememberLayerBackdrop()

    val barHeight = 64.dp
    val barPaddingH = 6.dp
    val barRadius = 32.dp

    var isDragging by remember { mutableStateOf(false) }
    var dragIndex by remember { mutableIntStateOf(selectedIndex.coerceIn(0, tabs.lastIndex)) }
    var dragVelocityPx by remember { mutableFloatStateOf(0f) }

    // Lens position in tab-index coordinates (0f .. lastIndex)
    val lensTabPos = remember { Animatable(selectedIndex.coerceIn(0, tabs.lastIndex).toFloat()) }
    // Lens swell / presence (0 = resting subtle glass pill, 1 = full swollen MeeTube NavLens!)
    val lensSwell = remember { Animatable(0f) }
    // Bar jiggle phase (0..1) on tab switches (exact MeeTube NavLens.jiggle)
    val jiggleT = remember { Animatable(1f) }
    var jiggleDir by remember { mutableFloatStateOf(1f) }

    val barPopScale by animateFloatAsState(
        targetValue = if (isDragging) 1.045f else 1f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = 420f),
        label = "bar_pop"
    )

    // Sync lens smoothly when external navigation changes selectedIndex
    LaunchedEffect(selectedIndex) {
        if (!isDragging) {
            val target = selectedIndex.coerceIn(0, tabs.lastIndex).toFloat()
            val prev = lensTabPos.value
            if (abs(target - prev) > 0.01f) {
                jiggleDir = if (target > prev) 1f else -1f
                if (!reduced) {
                    launch {
                        jiggleT.snapTo(0f)
                        jiggleT.animateTo(1f, tween(durationMillis = 620))
                    }
                    launch {
                        lensSwell.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 900f))
                        delay(180)
                        if (!isDragging) {
                            lensSwell.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 550f))
                        }
                    }
                }
                lensTabPos.animateTo(
                    targetValue = target,
                    animationSpec = spring(dampingRatio = 0.78f, stiffness = 880f)
                )
            }
        }
    }

    val activeTint = if (isDark) Color(0xFF6B7CFF) else Color(0xFF0A84FF)
    val inactiveTint = if (isDark) Color(0xFFB5B5BE) else Color(0xFF5A5A62)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .height(barHeight + 16.dp), // extra vertical room so swollen NavLens overflows cleanly!
        contentAlignment = Alignment.Center
    ) {
        val totalBarWidthPx = with(density) { maxWidth.toPx() }
        val innerPadPx = with(density) { barPaddingH.toPx() }
        val usableWidthPx = (totalBarWidthPx - innerPadPx * 2f).coerceAtLeast(1f)
        val tabWidthPx = usableWidthPx / tabs.size
        val tabWidthDp = with(density) { tabWidthPx.toDp() }

        val wobble = LiquidGlassMath.barWobble(jiggleT.value)
        val leanPx = with(density) { 5.dp.toPx() } * jiggleDir * wobble

        // Layer 1: Floating Glass Bar + Tabs Row (captured into `barBackdrop` for NavLens!)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(barHeight)
                .graphicsLayer {
                    scaleX = barPopScale * (1f + 0.024f * wobble)
                    scaleY = barPopScale * (1f - 0.032f * wobble)
                    translationX = leanPx
                }
                .layerBackdrop(barBackdrop)
                .liquidGlassSurface(
                    cornerRadius = barRadius,
                    blurRadius = 8.dp,
                    enableLens = true,
                    refractionHeight = 16.dp,
                    refractionAmount = 20.dp,
                    enableGrain = true,
                    tintColor = if (isDark) Color(0xBA08080A) else Color(0xD9F2F2F4),
                    backdropOverride = pageBackdrop
                )
                .pointerInput(tabs.size, selectedIndex) {
                    detectTapGestures { offset ->
                        val idx = ((offset.x - innerPadPx) / tabWidthPx)
                            .toInt()
                            .coerceIn(0, tabs.lastIndex)
                        haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                        if (idx != selectedIndex) {
                            onSelectTab(idx)
                        } else if (!reduced) {
                            // Playful ripple swell even when re-tapping active tab
                            scope.launch {
                                lensSwell.animateTo(0.85f, spring(dampingRatio = 0.65f, stiffness = 900f))
                                lensSwell.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 500f))
                            }
                        }
                    }
                }
                .pointerInput(tabs.size) {
                    detectHorizontalDragGestures(
                        onDragStart = { startOffset ->
                            isDragging = true
                            dragVelocityPx = 0f
                            val startPos = ((startOffset.x - innerPadPx) / tabWidthPx - 0.5f)
                                .coerceIn(0f, tabs.lastIndex.toFloat())
                            dragIndex = startPos.roundToInt().coerceIn(0, tabs.lastIndex)
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            scope.launch {
                                lensTabPos.snapTo(startPos)
                                lensSwell.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 850f))
                            }
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            dragVelocityPx = dragAmount
                            val rawPos = ((change.position.x - innerPadPx) / tabWidthPx - 0.5f)
                            val clampedPos = rawPos.coerceIn(-0.15f, tabs.lastIndex + 0.15f)
                            val nearest = rawPos.roundToInt().coerceIn(0, tabs.lastIndex)
                            if (nearest != dragIndex) {
                                dragIndex = nearest
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            scope.launch {
                                lensTabPos.snapTo(clampedPos)
                            }
                        },
                        onDragEnd = {
                            val targetIdx = dragIndex.coerceIn(0, tabs.lastIndex)
                            isDragging = false
                            dragVelocityPx = 0f
                            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                            onSelectTab(targetIdx)
                            scope.launch {
                                launch {
                                    lensTabPos.animateTo(
                                        targetIdx.toFloat(),
                                        spring(dampingRatio = 0.76f, stiffness = 820f)
                                    )
                                }
                                launch {
                                    delay(120)
                                    lensSwell.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 520f))
                                }
                            }
                        },
                        onDragCancel = {
                            isDragging = false
                            dragVelocityPx = 0f
                            scope.launch {
                                launch {
                                    lensTabPos.animateTo(
                                        selectedIndex.coerceIn(0, tabs.lastIndex).toFloat(),
                                        spring(dampingRatio = 0.78f, stiffness = 820f)
                                    )
                                }
                                launch {
                                    lensSwell.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 520f))
                                }
                            }
                        }
                    )
                }
        ) {
            // Subtle MeeTube NavBloom indigo-blue radial glow behind the active/hovered tab
            Canvas(modifier = Modifier.fillMaxSize()) {
                val centerX = innerPadPx + (lensTabPos.value + 0.5f) * tabWidthPx
                val centerY = size.height * 0.5f
                val glowRadius = tabWidthPx * 0.85f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            activeTint.copy(alpha = if (isDark) 0.34f else 0.18f),
                            Color.Transparent
                        ),
                        center = Offset(centerX, centerY),
                        radius = glowRadius
                    ),
                    radius = glowRadius,
                    center = Offset(centerX, centerY)
                )
            }

            // Tab icons + labels (refracted by NavLens above!)
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = barPaddingH),
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEachIndexed { index, tab ->
                    val isLit = if (isDragging) index == dragIndex else index == selectedIndex
                    val itemColor = if (isLit) activeTint else inactiveTint
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        if (tab.drawableRes != null) {
                            Icon(
                                painter = painterResource(tab.drawableRes),
                                contentDescription = stringResource(tab.labelRes),
                                tint = itemColor,
                                modifier = Modifier.size(22.dp)
                            )
                        } else if (tab.imageVector != null) {
                            Icon(
                                imageVector = tab.imageVector,
                                contentDescription = stringResource(tab.labelRes),
                                tint = itemColor,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = stringResource(tab.labelRes),
                            color = itemColor,
                            fontSize = 11.sp,
                            fontWeight = if (isLit) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Layer 2 (Sibling ON TOP, zIndex 2f): EXACT MeeTube NavLens Crystal-Clear Refractive Droplet!
        // Samples `barBackdrop`, magnifies 1.10x, 0dp blur, vivid 7-band rainbow chromatic dispersion,
        // swells taller than the bar on tap/drag, and glows with MeeTube's 45° additive specular rim!
        val swell = lensSwell.value.coerceIn(0f, 1f)
        val stretch = if (isDragging) {
            (0.18f * tanh(abs(dragVelocityPx) / 28f)).coerceIn(0f, 0.22f)
        } else {
            0f
        }

        val restW = (tabWidthDp - 4.dp).coerceAtLeast(64.dp)
        val swollenW = restW + 14.dp
        val lensW = restW + (swollenW - restW) * swell
        val restH = 52.dp
        val swollenH = barHeight + 10.dp // visibly swells PAST the bar like MeeTube Image 1!
        val lensH = restH + (swollenH - restH) * swell
        val lensCenterX = innerPadPx + (lensTabPos.value + 0.5f) * tabWidthPx
        val lensWidthPx = with(density) { lensW.toPx() }
        val offsetX = (lensCenterX - lensWidthPx * 0.5f)
            .coerceIn(0f, (totalBarWidthPx - lensWidthPx).coerceAtLeast(0f))

        val refractionH = (12f + 8f * swell).dp
        val refractionAmt = (20f + 16f * swell).dp
        val magnify = 1.03f + 0.11f * swell

        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .zIndex(2f)
                .graphicsLayer {
                    translationX = offsetX + leanPx
                    scaleX = 1f + stretch
                    scaleY = 1f - stretch * 0.35f
                }
                .width(lensW)
                .height(lensH)
                .meeTubeLiquidLens(
                    backdrop = barBackdrop,
                    cornerRadius = lensH / 2f,
                    refractionHeight = refractionH,
                    refractionAmount = refractionAmt,
                    magnify = magnify,
                    frostAlpha = 0.05f + 0.03f * swell,
                    rimAlpha = 0.62f + 0.36f * swell,
                    blurRadius = 0.dp
                )
        )
    }
}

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

@file:OptIn(ExperimentalEncodingApi::class)

package me.kavishdevar.librepods.presentation.components

import android.annotation.SuppressLint
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.VerticalDivider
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.data.NoiseControlMode
import me.kavishdevar.librepods.presentation.theme.DesignSystem
import me.kavishdevar.librepods.presentation.theme.LibrePodsTheme
import me.kavishdevar.librepods.presentation.theme.LocalDesignSystem
import me.kavishdevar.librepods.presentation.theme.LocalLiquidGlassEnabled
import me.kavishdevar.librepods.presentation.theme.LocalLiquidGlassReduced
import me.kavishdevar.librepods.presentation.theme.liquidGlassPill
import me.kavishdevar.librepods.presentation.theme.liquidGlassSurface
import me.kavishdevar.librepods.presentation.theme.meeTubeLiquidLens
import me.kavishdevar.librepods.presentation.theme.sectionHeader
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@SuppressLint("UnspecifiedRegisterReceiverFlag", "UnusedBoxWithConstraintsScope")
@Composable
fun NoiseControlSettings(
    showOffListeningMode: Boolean,
    noiseControlModeValue: Int,
    onNoiseControlModeChanged: (Int) -> Unit,
    showTransparency: Boolean = true,
    showAdaptive: Boolean = true,
    showNoiseCancellation: Boolean = true
) {
    val liquidGlass = LocalLiquidGlassEnabled.current
    val isDark = isSystemInDarkTheme()
    if (liquidGlass) {
        val options = buildList {
            if (showOffListeningMode) {
                add(Triple(NoiseControlMode.OFF, R.string.off, R.drawable.noise_cancellation))
            }
            if (showTransparency) {
                add(Triple(NoiseControlMode.TRANSPARENCY, R.string.transparency, R.drawable.transparency))
            }
            if (showAdaptive) {
                add(Triple(NoiseControlMode.ADAPTIVE, R.string.adaptive, R.drawable.adaptive))
            }
            if (showNoiseCancellation) {
                add(Triple(NoiseControlMode.NOISE_CANCELLATION, R.string.noise_cancellation, R.drawable.noise_cancellation))
            }
        }
        if (options.isNotEmpty()) {
            LiquidGlassListeningModeBar(
                options = options,
                noiseControlModeValue = noiseControlModeValue,
                onNoiseControlModeChanged = onNoiseControlModeChanged
            )
        }
        return
    }
    when (LocalDesignSystem.current) {
        DesignSystem.Material -> {
            val options = buildList {
                if (showOffListeningMode) {
                    add(
                        Triple(
                            NoiseControlMode.OFF,
                            R.string.off,
                            R.drawable.noise_cancellation
                        )
                    )
                }

                if (showTransparency) {
                    add(
                        Triple(
                            NoiseControlMode.TRANSPARENCY,
                            R.string.transparency,
                            R.drawable.transparency
                        )
                    )
                }
                if (showAdaptive) {
                    add(
                        Triple(
                            NoiseControlMode.ADAPTIVE,
                            R.string.adaptive,
                            R.drawable.adaptive
                        )
                    )
                }
                if (showNoiseCancellation) {
                    add(
                        Triple(
                            NoiseControlMode.NOISE_CANCELLATION,
                            R.string.noise_cancellation,
                            R.drawable.noise_cancellation
                        )
                    )
                }
            }
            if (options.isEmpty()) return

            val selectedMode = NoiseControlMode.entries[(noiseControlModeValue - 1).coerceIn(0, NoiseControlMode.entries.lastIndex)]

            Column {
                Box(
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .padding(top = 4.dp, bottom = 12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.listening_mode),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelSmallEmphasized
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (liquidGlass) {
                                Modifier
                                    .liquidGlassSurface(
                                        cornerRadius = 28.dp,
                                        blurRadius = 22.dp,
                                        enableLens = true,
                                        refractionHeight = 14.dp,
                                        refractionAmount = 18.dp,
                                        enableGrain = true
                                    )
                                    .padding(10.dp)
                            } else Modifier
                        ),
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                ) {
                    options.forEachIndexed { index, (mode, labelRes, iconRes) ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            ToggleButton(
                                checked = selectedMode == mode,
                                onCheckedChange = {
                                    if (it) {
                                        onNoiseControlModeChanged(mode.ordinal + 1)
                                    }
                                },
                                shapes = when (index) {
                                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                },
                                colors = if (liquidGlass) {
                                    ToggleButtonDefaults.toggleButtonColors(
                                        containerColor = if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f),
                                        checkedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.34f else 0.22f),
                                        checkedContentColor = if (isDark) Color.White else MaterialTheme.colorScheme.primary
                                    )
                                } else {
                                    ToggleButtonDefaults.toggleButtonColors()
                                        .copy(containerColor = MaterialTheme.colorScheme.surface)
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    bitmap = ImageBitmap.imageResource(iconRes),
                                    contentDescription = null,
                                    modifier = Modifier.size(42.dp)
                                )
                            }

                            Text(
                                text = stringResource(labelRes),
                                style = MaterialTheme.typography.labelSmall,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }

        DesignSystem.Apple -> {
            val isDarkTheme = isSystemInDarkTheme()
            val backgroundColor = if (isDarkTheme) Color(0xFF1C1C1E) else Color(0xFFE3E3E8)
            val textColor = if (isDarkTheme) Color.White else Color.Black
            val textColorSelected = if (isDarkTheme) Color.White else Color.Black
            val selectedBackground = if (isDarkTheme) Color(0xBF5C5A5F) else Color(0xFFFFFFFF)

            val noiseControlMode = remember { mutableStateOf(NoiseControlMode.OFF) }

            val d1a = remember { mutableFloatStateOf(0f) }
            val d2a = remember { mutableFloatStateOf(0f) }
            val d3a = remember { mutableFloatStateOf(0f) }

            // this function exists solely for the dividers, should get rid of it
            fun onModeSelected(mode: NoiseControlMode, received: Boolean = false) {
                val previousMode = noiseControlMode.value

                val targetMode = if (!showOffListeningMode && mode == NoiseControlMode.OFF) {
                     NoiseControlMode.TRANSPARENCY
                } else {
                    mode
                }

                noiseControlMode.value = targetMode

                if (!received && targetMode != previousMode) onNoiseControlModeChanged(targetMode.ordinal + 1)


                when (noiseControlMode.value) {
                    NoiseControlMode.NOISE_CANCELLATION -> {
                        d1a.floatValue = 1f
                        d2a.floatValue = 1f
                        d3a.floatValue = 0f
                    }
                    NoiseControlMode.OFF -> {
                        d1a.floatValue = 0f
                        d2a.floatValue = 1f
                        d3a.floatValue = 1f
                    }
                    NoiseControlMode.ADAPTIVE -> {
                        d1a.floatValue = 1f
                        d2a.floatValue = 0f
                        d3a.floatValue = 0f
                    }
                    NoiseControlMode.TRANSPARENCY -> {
                        d1a.floatValue = 0f
                        d2a.floatValue = 0f
                        d3a.floatValue = 1f
                    }
                }
            }


            val index = (noiseControlModeValue - 1).coerceIn(0, NoiseControlMode.entries.size - 1)
            noiseControlMode.value = NoiseControlMode.entries[index]

            onModeSelected(noiseControlMode.value, received = true)

            Box(
                modifier = Modifier
                    .background(if (liquidGlass) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 16.dp)
                    .padding(top = 4.dp, bottom = 4.dp)
            ) {
                Text(
                    text = stringResource(R.string.listening_mode),
                    color = MaterialTheme.colorScheme.sectionHeader,
                    style = MaterialTheme.typography.labelSmallEmphasized
                )
            }
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
            ) {
                val density = LocalDensity.current
                val buttonCount = if (showOffListeningMode) 4 else 3
                val buttonWidth = maxWidth / buttonCount

                val isDragging = remember { mutableStateOf(false) }
                var dragOffset by remember {
                    mutableFloatStateOf(
                        with(density) {
                            when(noiseControlMode.value) {
                                NoiseControlMode.OFF -> if (showOffListeningMode) 0f else buttonWidth.toPx()
                                NoiseControlMode.TRANSPARENCY -> if (showOffListeningMode) buttonWidth.toPx() else 0f
                                NoiseControlMode.ADAPTIVE -> if (showOffListeningMode) (buttonWidth * 2).toPx() else buttonWidth.toPx()
                                NoiseControlMode.NOISE_CANCELLATION -> if (showOffListeningMode) (buttonWidth * 3).toPx() else (buttonWidth * 2).toPx()
                            }
                        }
                    )
                }

                val animationSpec: AnimationSpec<Float> = SpringSpec(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                    visibilityThreshold = 0.01f
                )

                val targetOffset = buttonWidth * when(noiseControlMode.value) {
                    NoiseControlMode.OFF -> if (showOffListeningMode) 0 else 1
                    NoiseControlMode.TRANSPARENCY -> if (showOffListeningMode) 1 else 0
                    NoiseControlMode.ADAPTIVE -> if (showOffListeningMode) 2 else 1
                    NoiseControlMode.NOISE_CANCELLATION -> if (showOffListeningMode) 3 else 2
                }

                val animatedOffset by animateFloatAsState(
                    targetValue = with(density) {
                        if (isDragging.value) dragOffset else targetOffset.toPx()
                    },
                    animationSpec = animationSpec,
                    label = "selector"
                )

                Column(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(60.dp)
                            .then(
                                if (liquidGlass) {
                                    Modifier.liquidGlassSurface(
                                        cornerRadius = 30.dp,
                                        blurRadius = 22.dp,
                                        enableLens = false
                                    )
                                } else {
                                    Modifier.background(backgroundColor, RoundedCornerShape(28.dp))
                                }
                            )
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (showOffListeningMode) {
                                NoiseControlButton(
                                    icon = ImageBitmap.imageResource(R.drawable.noise_cancellation),
                                    onClick = { onModeSelected(NoiseControlMode.OFF) },
                                    textColor = if (noiseControlMode.value == NoiseControlMode.OFF) textColorSelected else textColor,
                                    modifier = Modifier.weight(1f),
                                    usePadding = false
                                )
                                VerticalDivider(
                                    thickness = 1.dp,
                                    modifier = Modifier
                                        .padding(vertical = 10.dp)
                                        .alpha(d1a.floatValue),
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                                )
                            }
                            NoiseControlButton(
                                icon = ImageBitmap.imageResource(R.drawable.transparency),
                                onClick = { onModeSelected(NoiseControlMode.TRANSPARENCY) },
                                textColor = if (noiseControlMode.value == NoiseControlMode.TRANSPARENCY) textColorSelected else textColor,
                                modifier = Modifier.weight(1f),
                                usePadding = false
                            )
                            VerticalDivider(
                                thickness = 1.dp,
                                modifier = Modifier
                                    .padding(vertical = 10.dp)
                                    .alpha(d2a.floatValue),
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                            )
                            NoiseControlButton(
                                icon = ImageBitmap.imageResource(R.drawable.adaptive),
                                onClick = { onModeSelected(NoiseControlMode.ADAPTIVE) },
                                textColor = if (noiseControlMode.value == NoiseControlMode.ADAPTIVE) textColorSelected else textColor,
                                modifier = Modifier.weight(1f),
                                usePadding = false
                            )
                            VerticalDivider(
                                thickness = 1.dp,
                                modifier = Modifier
                                    .padding(vertical = 10.dp)
                                    .alpha(d3a.floatValue),
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                            )
                            NoiseControlButton(
                                icon = ImageBitmap.imageResource(R.drawable.noise_cancellation),
                                onClick = { onModeSelected(NoiseControlMode.NOISE_CANCELLATION) },
                                textColor = if (noiseControlMode.value == NoiseControlMode.NOISE_CANCELLATION) textColorSelected else textColor,
                                modifier = Modifier.weight(1f),
                                usePadding = false
                            )
                        }

                        Box(
                            modifier = Modifier
                                .width(buttonWidth)
                                .fillMaxHeight()
                                .offset { IntOffset(animatedOffset.roundToInt(), 0) }
                                .zIndex(0f)
                                .draggable(
                                    orientation = Orientation.Horizontal,
                                    state = rememberDraggableState { delta ->
                                        dragOffset = (dragOffset + delta).coerceIn(
                                            0f,
                                            with(density) { (buttonWidth * (buttonCount - 1)).toPx() }
                                        )
                                    },
                                    onDragStarted = { isDragging.value = true },
                                    onDragStopped = {
                                        isDragging.value = false
                                        val position =
                                            dragOffset / with(density) { buttonWidth.toPx() }
                                        val newIndex = position.roundToInt()
                                        val newMode = when (newIndex) {
                                            0 -> if (showOffListeningMode) NoiseControlMode.OFF else NoiseControlMode.TRANSPARENCY
                                            1 -> if (showOffListeningMode) NoiseControlMode.TRANSPARENCY else NoiseControlMode.ADAPTIVE
                                            2 -> if (showOffListeningMode) NoiseControlMode.ADAPTIVE else NoiseControlMode.NOISE_CANCELLATION
                                            3 -> NoiseControlMode.NOISE_CANCELLATION
                                            else -> noiseControlMode.value // Keep current if index is invalid
                                        }
                                        onModeSelected(newMode)
                                    }
                                )
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(3.dp)
                                    .then(
                                        if (liquidGlass) {
                                            Modifier.liquidGlassPill(
                                                cornerRadius = 26.dp,
                                                tintColor = if (isDarkTheme) {
                                                    Color.White.copy(alpha = 0.22f)
                                                } else {
                                                    Color.White.copy(alpha = 0.84f)
                                                }
                                            )
                                        } else {
                                            Modifier.background(selectedBackground, RoundedCornerShape(26.dp))
                                        }
                                    )
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .zIndex(1f)
                        ) {
                            if (showOffListeningMode) {
                                NoiseControlButton(
                                    icon = ImageBitmap.imageResource(R.drawable.noise_cancellation),
                                    onClick = { onModeSelected(NoiseControlMode.OFF) },
                                    textColor = if (noiseControlMode.value == NoiseControlMode.OFF) textColorSelected else textColor,
                                    modifier = Modifier.weight(1f),
                                    usePadding = false
                                )
                                VerticalDivider(
                                    thickness = 1.dp,
                                    modifier = Modifier
                                        .padding(vertical = 10.dp)
                                        .alpha(d1a.floatValue),
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                                )
                            }
                            NoiseControlButton(
                                icon = ImageBitmap.imageResource(R.drawable.transparency),
                                onClick = { onModeSelected(NoiseControlMode.TRANSPARENCY) },
                                textColor = if (noiseControlMode.value == NoiseControlMode.TRANSPARENCY) textColorSelected else textColor,
                                modifier = Modifier.weight(1f),
                                usePadding = false
                            )
                            VerticalDivider(
                                thickness = 1.dp,
                                modifier = Modifier
                                    .padding(vertical = 10.dp)
                                    .alpha(d2a.floatValue),
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                            )
                            NoiseControlButton(
                                icon = ImageBitmap.imageResource(R.drawable.adaptive),
                                onClick = { onModeSelected(NoiseControlMode.ADAPTIVE) },
                                textColor = if (noiseControlMode.value == NoiseControlMode.ADAPTIVE) textColorSelected else textColor,
                                modifier = Modifier.weight(1f),
                                usePadding = false
                            )
                            VerticalDivider(
                                thickness = 1.dp,
                                modifier = Modifier
                                    .padding(vertical = 10.dp)
                                    .alpha(d3a.floatValue),
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                            )
                            NoiseControlButton(
                                icon = ImageBitmap.imageResource(R.drawable.noise_cancellation),
                                onClick = { onModeSelected(NoiseControlMode.NOISE_CANCELLATION) },
                                textColor = if (noiseControlMode.value == NoiseControlMode.NOISE_CANCELLATION) textColorSelected else textColor,
                                modifier = Modifier.weight(1f),
                                usePadding = false
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                    ) {
                        if (showOffListeningMode) {
                            Text(
                                text = stringResource(R.string.off),
                                style = TextStyle(fontSize = 12.sp, color = textColor),
                                textAlign = TextAlign.Center,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Text(
                            text = stringResource(R.string.transparency),
                            style = TextStyle(fontSize = 12.sp, color = textColor),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = stringResource(R.string.adaptive),
                            style = TextStyle(fontSize = 12.sp, color = textColor),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = stringResource(R.string.noise_cancellation),
                            style = TextStyle(fontSize = 12.sp, color = textColor),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}


@SuppressLint("UnusedBoxWithConstraintsScope")
@Composable
private fun LiquidGlassListeningModeBar(
    options: List<Triple<NoiseControlMode, Int, Int>>,
    noiseControlModeValue: Int,
    onNoiseControlModeChanged: (Int) -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val reduced = LocalLiquidGlassReduced.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val selectedMode = NoiseControlMode.entries[(noiseControlModeValue - 1).coerceIn(0, NoiseControlMode.entries.lastIndex)]
    val selectedIndex = options.indexOfFirst { it.first == selectedMode }.coerceAtLeast(0)

    val trackBackdrop = rememberLayerBackdrop()
    val lensPos = remember { Animatable(selectedIndex.toFloat()) }
    val lensSwell = remember { Animatable(0f) }

    var isDragging by remember { mutableStateOf(false) }
    var dragIndex by remember { mutableIntStateOf(selectedIndex) }
    var dragVelocity by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(selectedIndex) {
        if (!isDragging) {
            if (abs(lensPos.value - selectedIndex.toFloat()) > 0.01f) {
                if (!reduced) {
                    launch {
                        lensSwell.animateTo(1f, spring(dampingRatio = 0.68f, stiffness = 850f))
                        delay(160)
                        if (!isDragging) {
                            lensSwell.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 500f))
                        }
                    }
                }
                lensPos.animateTo(
                    selectedIndex.toFloat(),
                    spring(dampingRatio = 0.75f, stiffness = 780f)
                )
            }
        }
    }

    val trackHeight = 68.dp
    val accentCyan = Color(0xFF38BDF8)
    val idleTint = if (isDark) Color(0xFFD1D1D6) else Color(0xFF2C2C2E)

    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .padding(top = 4.dp, bottom = 6.dp)
        ) {
            Text(
                text = stringResource(R.string.listening_mode),
                color = if (LocalDesignSystem.current == DesignSystem.Material) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.sectionHeader
                },
                style = MaterialTheme.typography.labelSmallEmphasized
            )
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(trackHeight + 18.dp), // room so swollen refractive droplet overhangs cleanly!
            contentAlignment = Alignment.Center
        ) {
            val totalWpx = with(density) { maxWidth.toPx() }
            val padPx = with(density) { 4.dp.toPx() }
            val usableWpx = (totalWpx - padPx * 2f).coerceAtLeast(1f)
            val segWpx = usableWpx / options.size
            val segWdp = with(density) { segWpx.toDp() }

            // Layer 1: Dark glass track + crisp icons & labels captured into `trackBackdrop`!
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(trackHeight)
                    .layerBackdrop(trackBackdrop)
                    .liquidGlassSurface(
                        cornerRadius = trackHeight / 2f,
                        tintColor = if (isDark) Color(0xFF1A1A1D) else Color(0xFFE6E6EC)
                    )
                    .pointerInput(options.size, selectedIndex) {
                        detectTapGestures { offset ->
                            val idx = ((offset.x - padPx) / segWpx).toInt().coerceIn(0, options.lastIndex)
                            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                            onNoiseControlModeChanged(options[idx].first.ordinal + 1)
                            if (idx == selectedIndex && !reduced) {
                                scope.launch {
                                    lensSwell.animateTo(0.9f, spring(dampingRatio = 0.65f, stiffness = 850f))
                                    lensSwell.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 500f))
                                }
                            }
                        }
                    }
                    .pointerInput(options.size) {
                        detectHorizontalDragGestures(
                            onDragStart = { start ->
                                isDragging = true
                                dragVelocity = 0f
                                val startPos = ((start.x - padPx) / segWpx - 0.5f)
                                    .coerceIn(0f, options.lastIndex.toFloat())
                                dragIndex = startPos.roundToInt().coerceIn(0, options.lastIndex)
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                scope.launch {
                                    lensPos.snapTo(startPos)
                                    lensSwell.animateTo(1f, spring(dampingRatio = 0.70f, stiffness = 850f))
                                }
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                dragVelocity = dragAmount
                                val raw = ((change.position.x - padPx) / segWpx - 0.5f)
                                val clamped = raw.coerceIn(-0.12f, options.lastIndex + 0.12f)
                                val nearest = raw.roundToInt().coerceIn(0, options.lastIndex)
                                if (nearest != dragIndex) {
                                    dragIndex = nearest
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                scope.launch { lensPos.snapTo(clamped) }
                            },
                            onDragEnd = {
                                val target = dragIndex.coerceIn(0, options.lastIndex)
                                isDragging = false
                                dragVelocity = 0f
                                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                                onNoiseControlModeChanged(options[target].first.ordinal + 1)
                                scope.launch {
                                    launch {
                                        lensPos.animateTo(
                                            target.toFloat(),
                                            spring(dampingRatio = 0.75f, stiffness = 780f)
                                        )
                                    }
                                    launch {
                                        delay(120)
                                        lensSwell.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 500f))
                                    }
                                }
                            },
                            onDragCancel = {
                                isDragging = false
                                dragVelocity = 0f
                                scope.launch {
                                    launch {
                                        lensPos.animateTo(
                                            selectedIndex.toFloat(),
                                            spring(dampingRatio = 0.75f, stiffness = 780f)
                                        )
                                    }
                                    launch {
                                        lensSwell.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 500f))
                                    }
                                }
                            }
                        )
                    }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    options.forEachIndexed { index, (_, labelRes, iconRes) ->
                        val isActive = if (isDragging) index == dragIndex else index == selectedIndex
                        val tint = if (isActive) accentCyan else idleTint
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                bitmap = ImageBitmap.imageResource(iconRes),
                                contentDescription = stringResource(labelRes),
                                tint = tint,
                                modifier = Modifier.size(28.dp)
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = stringResource(labelRes),
                                color = tint,
                                fontSize = 11.sp,
                                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }

            // Layer 2 (Sibling ON TOP, zIndex 2f): Crystal-Clear Rainbow-Refraction Liquid Glass Droplet!
            // Physically magnifies & refracts the icons & labels right underneath with 7-band dispersion!
            val swell = lensSwell.value.coerceIn(0f, 1f)
            val stretch = if (isDragging) (0.16f * tanh(abs(dragVelocity) / 26f)).coerceIn(0f, 0.20f) else 0f

            val restW = (segWdp + 4.dp).coerceAtLeast(72.dp)
            val swollenW = restW + 18.dp
            val lensW = restW + (swollenW - restW) * swell
            val restH = trackHeight - 4.dp
            val swollenH = trackHeight + 14.dp // dramatically overflows the track just like Image 2!
            val lensH = restH + (swollenH - restH) * swell

            val lensWpx = with(density) { lensW.toPx() }
            val centerX = padPx + (lensPos.value + 0.5f) * segWpx
            val offsetX = (centerX - lensWpx * 0.5f).coerceIn(0f, (totalWpx - lensWpx).coerceAtLeast(0f))

            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .zIndex(2f)
                    .graphicsLayer {
                        translationX = offsetX
                        scaleX = 1f + stretch
                        scaleY = 1f - stretch * 0.35f
                    }
                    .width(lensW)
                    .height(lensH)
                    .meeTubeLiquidLens(
                        backdrop = trackBackdrop,
                        cornerRadius = lensH / 2f,
                        refractionHeight = (14f + 8f * swell).dp,
                        refractionAmount = (24f + 16f * swell).dp,
                        magnify = 1.06f + 0.10f * swell,
                        frostAlpha = 0.04f + 0.03f * swell,
                        rimAlpha = 0.72f + 0.28f * swell,
                        blurRadius = 0.dp
                    )
            )
        }
    }
}

@Preview
@Composable
fun NoiseControlSettingsPreview() {
    LibrePodsTheme(
        m3eEnabled = true
    ) {
        Box(
            modifier = Modifier.background(MaterialTheme.colorScheme.surfaceContainer)
        ) {
            NoiseControlSettings(
                showOffListeningMode = false,
                noiseControlModeValue = 2,
                onNoiseControlModeChanged = { }
            )
        }
    }
}

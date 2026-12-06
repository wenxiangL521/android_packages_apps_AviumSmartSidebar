/*
 * Copyright (C) 2026 The AviumUI Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.avium.smartsidebar.ui.settings

import android.os.UserHandle
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.avium.smartsidebar.R
import org.avium.smartsidebar.SmartSidebarConfig
import org.avium.smartsidebar.util.SidebarApps
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private data class TriggerEdgeOption(
    val side: Int,
    val labelRes: Int,
    val descRes: Int,
    val icon: ImageVector,
)

private fun snapHoldDelay(ms: Int): Int =
    ((ms / 10f).roundToInt() * 10).coerceIn(
        SmartSidebarConfig.MIN_HOLD_DELAY_MS,
        SmartSidebarConfig.MAX_HOLD_DELAY_MS,
    )

/**
 * 24dp Material Symbols Rounded style edge icons matching AviumSystemUIEX's
 * `ic_launch_mode_window` stroke weight (2dp rounded frame + filled sidebar pill).
 */
private fun buildEdgeIcon(name: String, showLeft: Boolean, showRight: Boolean): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        // Outer rounded frame (2dp stroke equivalent, matching ic_launch_mode_window.xml)
        path(fill = SolidColor(Color.White)) {
            moveTo(19f, 4f)
            horizontalLineTo(5f)
            curveTo(3.9f, 4f, 3f, 4.9f, 3f, 6f)
            verticalLineTo(18f)
            curveTo(3f, 19.1f, 3.9f, 20f, 5f, 20f)
            horizontalLineTo(19f)
            curveTo(20.1f, 20f, 21f, 19.1f, 21f, 18f)
            verticalLineTo(6f)
            curveTo(21f, 4.9f, 20.1f, 4f, 19f, 4f)
            close()
            moveTo(19f, 18f)
            horizontalLineTo(5f)
            verticalLineTo(6f)
            horizontalLineTo(19f)
            verticalLineTo(18f)
            close()
        }
        val pillWidth = if (showLeft && showRight) 3.4f else 4.0f
        if (showLeft) {
            val l = 6.5f
            val r = l + pillWidth
            path(fill = SolidColor(Color.White)) {
                moveTo(l + 1f, 8f)
                horizontalLineTo(r - 1f)
                curveTo(r - 0.45f, 8f, r, 8.45f, r, 9f)
                verticalLineTo(15f)
                curveTo(r, 15.55f, r - 0.45f, 16f, r - 1f, 16f)
                horizontalLineTo(l + 1f)
                curveTo(l + 0.45f, 16f, l, 15.55f, l, 15f)
                verticalLineTo(9f)
                curveTo(l, 8.45f, l + 0.45f, 8f, l + 1f, 8f)
                close()
            }
        }
        if (showRight) {
            val r = 17.5f
            val l = r - pillWidth
            path(fill = SolidColor(Color.White)) {
                moveTo(l + 1f, 8f)
                horizontalLineTo(r - 1f)
                curveTo(r - 0.45f, 8f, r, 8.45f, r, 9f)
                verticalLineTo(15f)
                curveTo(r, 15.55f, r - 0.45f, 16f, r - 1f, 16f)
                horizontalLineTo(l + 1f)
                curveTo(l + 0.45f, 16f, l, 15.55f, l, 15f)
                verticalLineTo(9f)
                curveTo(l, 8.45f, l + 0.45f, 8f, l + 1f, 8f)
                close()
            }
        }
    }.build()

private val EdgeLeftIcon: ImageVector by lazy { buildEdgeIcon("EdgeLeft", showLeft = true, showRight = false) }
private val EdgeRightIcon: ImageVector by lazy { buildEdgeIcon("EdgeRight", showLeft = false, showRight = true) }
private val EdgeBothIcon: ImageVector by lazy { buildEdgeIcon("EdgeBoth", showLeft = true, showRight = true) }

@Composable
fun SidebarSettingsScreen(
    refreshTick: Int,
    onBack: () -> Unit,
    onOpenManageApps: () -> Unit,
    onOpenBlacklist: () -> Unit,
) {
    val context = LocalContext.current
    val userId = remember { UserHandle.myUserId() }
    val maxApps = SidebarApps.MAX_RESIDENT_APPS

    var enabled by remember { mutableStateOf(SmartSidebarConfig.isEnabled()) }
    var selectedAppsCount by remember { mutableIntStateOf(0) }
    var blacklistCount by remember { mutableIntStateOf(0) }
    var triggerSide by remember { mutableIntStateOf(SmartSidebarConfig.DEFAULT_SIDE) }
    var triggerDistanceDp by remember { mutableFloatStateOf(SmartSidebarConfig.DEFAULT_TRIGGER_DISTANCE_DP.toFloat()) }
    var holdDelayMs by remember { mutableFloatStateOf(SmartSidebarConfig.DEFAULT_HOLD_DELAY_MS.toFloat()) }
    var landscapeEnabled by remember { mutableStateOf(true) }
    var animationsEnabled by remember { mutableStateOf(true) }

    LaunchedEffect(refreshTick) {
        val cr = context.contentResolver
        enabled = SmartSidebarConfig.isEnabled()
        selectedAppsCount = SmartSidebarConfig.getApps(cr, userId).size.coerceAtMost(maxApps)
        blacklistCount = SmartSidebarConfig.getBlacklist(cr, userId).size
        triggerSide = SmartSidebarConfig.getSide(cr, userId)
        triggerDistanceDp = SmartSidebarConfig.getTriggerDistanceDp(cr, userId).toFloat()
        val rawHold = SmartSidebarConfig.getHoldDelayMs(cr, userId)
        val snappedHold = snapHoldDelay(rawHold)
        holdDelayMs = snappedHold.toFloat()
        if (snappedHold != rawHold) {
            SmartSidebarConfig.setHoldDelayMs(cr, userId, snappedHold)
        }
        landscapeEnabled = SmartSidebarConfig.isLandscapeEnabled(cr, userId)
        animationsEnabled = SmartSidebarConfig.isAnimationsEnabled(cr, userId)
    }

    SidebarSettingsScaffold(
        title = stringResource(R.string.settings_title),
        onBack = onBack,
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp),
        ) {
            // 1. Master Switch
            item(key = "master_switch") {
                SettingsCardGroup {
                    SettingsSwitchItem(
                        title = stringResource(R.string.master_switch_title),
                        summary = stringResource(R.string.master_switch_summary),
                        checked = enabled,
                        position = SettingsCardPosition.Single,
                        onCheckedChange = { next ->
                            enabled = next
                            SmartSidebarConfig.setEnabled(next)
                        },
                    )
                }
            }

            // 2. Application Management
            item(key = "section_apps") {
                SettingsSectionHeader(title = stringResource(R.string.section_manage))
                SettingsCardGroup {
                    SettingsPreferenceItem(
                        title = stringResource(R.string.manage_apps_title),
                        summary = stringResource(R.string.manage_apps_summary),
                        badgeText = stringResource(R.string.selected_count_badge, selectedAppsCount, maxApps),
                        showChevron = true,
                        position = SettingsCardPosition.First,
                        onClick = onOpenManageApps,
                    )
                    SettingsPreferenceItem(
                        title = stringResource(R.string.blacklist_title),
                        summary = stringResource(R.string.blacklist_summary),
                        badgeText = if (blacklistCount > 0) {
                            stringResource(R.string.blacklist_count_badge, blacklistCount)
                        } else {
                            null
                        },
                        showChevron = true,
                        position = SettingsCardPosition.Last,
                        onClick = onOpenBlacklist,
                    )
                }
            }

            // 3. Gesture Settings
            item(key = "section_gesture") {
                SettingsSectionHeader(title = stringResource(R.string.section_gesture))
                SettingsCardGroup {
                    TriggerEdgeCard(
                        selectedSide = triggerSide,
                        enabled = enabled,
                        position = SettingsCardPosition.First,
                        onSelect = { side ->
                            triggerSide = side
                            SmartSidebarConfig.setSide(context.contentResolver, userId, side)
                        },
                    )
                    TriggerPreviewCard(
                        selectedSide = triggerSide,
                        distanceDp = triggerDistanceDp,
                        holdDelayMs = holdDelayMs,
                        gestureEnabled = enabled,
                        position = SettingsCardPosition.Middle,
                    )
                    SettingsSliderItem(
                        title = stringResource(R.string.trigger_distance_title),
                        value = triggerDistanceDp,
                        valueRange = SmartSidebarConfig.MIN_TRIGGER_DISTANCE_DP.toFloat()..
                            SmartSidebarConfig.MAX_TRIGGER_DISTANCE_DP.toFloat(),
                        hapticStep = 4,
                        valueLabel = { dp -> context.getString(R.string.value_dp, dp) },
                        position = SettingsCardPosition.Middle,
                        enabled = enabled,
                        onValueChange = { next ->
                            triggerDistanceDp = next
                            SmartSidebarConfig.setTriggerDistanceDp(
                                context.contentResolver,
                                userId,
                                next.roundToInt(),
                            )
                        },
                    )
                    SettingsSliderItem(
                        title = stringResource(R.string.hold_delay_title),
                        value = holdDelayMs,
                        valueRange = SmartSidebarConfig.MIN_HOLD_DELAY_MS.toFloat()..
                            SmartSidebarConfig.MAX_HOLD_DELAY_MS.toFloat(),
                        hapticStep = 25,
                        valueLabel = { ms -> context.getString(R.string.value_ms, ms) },
                        position = SettingsCardPosition.Last,
                        enabled = enabled,
                        onValueChange = { next ->
                            val snapped = snapHoldDelay(next.roundToInt())
                            holdDelayMs = snapped.toFloat()
                            SmartSidebarConfig.setHoldDelayMs(
                                context.contentResolver,
                                userId,
                                snapped,
                            )
                        },
                    )
                }
            }

            // 4. Display & Behavior
            item(key = "section_behavior") {
                SettingsSectionHeader(title = stringResource(R.string.section_behavior))
                SettingsCardGroup {
                    SettingsSwitchItem(
                        title = stringResource(R.string.landscape_title),
                        summary = stringResource(R.string.landscape_summary),
                        checked = landscapeEnabled,
                        position = SettingsCardPosition.First,
                        enabled = enabled,
                        onCheckedChange = { next ->
                            landscapeEnabled = next
                            SmartSidebarConfig.setLandscapeEnabled(context.contentResolver, userId, next)
                        },
                    )
                    SettingsSwitchItem(
                        title = stringResource(R.string.animations_title),
                        summary = stringResource(R.string.animations_summary),
                        checked = animationsEnabled,
                        position = SettingsCardPosition.Last,
                        enabled = enabled,
                        onCheckedChange = { next ->
                            animationsEnabled = next
                            SmartSidebarConfig.setAnimationsEnabled(context.contentResolver, userId, next)
                        },
                    )
                }
            }

            // 5. Footer Info
            item(key = "footer_hint") {
                SettingsFooterInfoCard(
                    text = stringResource(R.string.gesture_footer_hint),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TriggerEdgeCard(
    selectedSide: Int,
    enabled: Boolean,
    position: SettingsCardPosition,
    onSelect: (Int) -> Unit,
) {
    val shape = animatedCardShape(position)
    val view = LocalView.current
    val options = remember {
        listOf(
            TriggerEdgeOption(
                side = SmartSidebarConfig.SIDE_LEFT,
                labelRes = R.string.side_left,
                descRes = R.string.side_left_desc,
                icon = EdgeLeftIcon,
            ),
            TriggerEdgeOption(
                side = SmartSidebarConfig.SIDE_RIGHT,
                labelRes = R.string.side_right,
                descRes = R.string.side_right_desc,
                icon = EdgeRightIcon,
            ),
            TriggerEdgeOption(
                side = SmartSidebarConfig.SIDE_BOTH,
                labelRes = R.string.side_both,
                descRes = R.string.side_both_desc,
                icon = EdgeBothIcon,
            ),
        )
    }
    val selectedOption = options.firstOrNull { it.side == selectedSide } ?: options.last()
    val fastEffects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val fastSpatial = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val cardAlpha by animateFloatAsState(
        targetValue = if (enabled) 1f else SettingsDisabledAlpha,
        animationSpec = fastEffects,
        label = "triggerEdgeAlpha",
    )

    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceBright,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(cardAlpha.coerceIn(0f, 1f))
                .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.side_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    AnimatedContent(
                        targetState = selectedOption.labelRes,
                        transitionSpec = { fadeIn(fastEffects) togetherWith fadeOut(fastEffects) },
                        label = "edgePillLabel",
                    ) { labelRes ->
                        Text(
                            text = stringResource(labelRes),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                options.forEach { option ->
                    val selected = option.side == selectedSide
                    val interactionSource = remember { MutableInteractionSource() }
                    val pressed by interactionSource.collectIsPressedAsState()
                    val tileScale by animateFloatAsState(
                        targetValue = when {
                            pressed && enabled -> 0.94f
                            selected -> 1f
                            else -> 0.98f
                        },
                        animationSpec = fastSpatial,
                        label = "edgeTileScale",
                    )
                    val tileBg by animateColorAsState(
                        targetValue = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                        label = "edgeTileBg",
                    )
                    val borderColor by animateColorAsState(
                        targetValue = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            Color.Transparent
                        },
                        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                        label = "edgeTileBorder",
                    )
                    val iconContainerColor by animateColorAsState(
                        targetValue = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                        label = "edgeIconBg",
                    )
                    val iconTint by animateColorAsState(
                        targetValue = if (selected) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                        label = "edgeIconTint",
                    )
                    val labelColor by animateColorAsState(
                        targetValue = if (selected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                        label = "edgeLabelColor",
                    )

                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = tileBg,
                        border = BorderStroke(1.5.dp, borderColor),
                        modifier = Modifier
                            .weight(1f)
                            .graphicsLayer {
                                scaleX = tileScale
                                scaleY = tileScale
                            }
                            .clip(RoundedCornerShape(18.dp))
                            .selectable(
                                selected = selected,
                                enabled = enabled,
                                interactionSource = interactionSource,
                                indication = null,
                                role = Role.RadioButton,
                                onClick = {
                                    if (!selected) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                        onSelect(option.side)
                                    }
                                },
                            ),
                    ) {
                        Box(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 14.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = iconContainerColor,
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = option.icon,
                                            contentDescription = null,
                                            tint = iconTint,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = stringResource(option.labelRes),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = labelColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                )
                            }

                            androidx.compose.animation.AnimatedVisibility(
                                visible = selected,
                                enter = fadeIn(fastEffects) + scaleIn(initialScale = 0.5f, animationSpec = fastSpatial),
                                exit = fadeOut(fastEffects) + scaleOut(targetScale = 0.5f, animationSpec = fastSpatial),
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(6.dp),
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.size(12.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            AnimatedContent(
                targetState = selectedOption.descRes,
                transitionSpec = { fadeIn(fastEffects) togetherWith fadeOut(fastEffects) },
                label = "edgeDescText",
            ) { descRes ->
                Text(
                    text = stringResource(descRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Exact spring easing used by [org.avium.smartsidebar.ui.SidebarPanelView.markShown]
 * (`stiffness = 350.0, damping = 28.0, duration = 420ms`).
 */
private val HarmonySidebarSpringEasing = Easing { fraction ->
    if (fraction <= 0f) return@Easing 0f
    if (fraction >= 1f) return@Easing 1f
    val stiffness = 350.0
    val damping = 28.0
    val durationSec = 0.420
    val omega0 = sqrt(stiffness)
    val zeta = damping / (2.0 * omega0)
    val omegaD = omega0 * sqrt(1.0 - zeta * zeta)
    val sinCoeff = zeta / sqrt(1.0 - zeta * zeta)
    val t = fraction * durationSec
    val decay = exp(-zeta * omega0 * t)
    (1.0 - decay * (cos(omegaD * t) + sinCoeff * sin(omegaD * t))).toFloat()
}

private val DecelerateEasing = Easing { f ->
    val inv = 1f - f
    1f - inv * inv
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TriggerPreviewCard(
    selectedSide: Int,
    distanceDp: Float,
    holdDelayMs: Float,
    gestureEnabled: Boolean,
    position: SettingsCardPosition,
) {
    val context = LocalContext.current
    val shape = animatedCardShape(position)
    val fastEffects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val isDark = isSystemInDarkTheme()

    val cardAlpha by animateFloatAsState(
        targetValue = if (gestureEnabled) 1f else SettingsDisabledAlpha,
        animationSpec = fastEffects,
        label = "previewCardAlpha",
    )

    val normalizedDistance = ((distanceDp - SmartSidebarConfig.MIN_TRIGGER_DISTANCE_DP) /
        (SmartSidebarConfig.MAX_TRIGGER_DISTANCE_DP - SmartSidebarConfig.MIN_TRIGGER_DISTANCE_DP).toFloat())
        .coerceIn(0f, 1f)

    // Real AOSP 16 BackPanel colors (exact same system color resources as BackPanel.kt!)
    val backPillBg = remember(context, isDark) {
        Color(
            context.getColor(
                if (isDark) {
                    com.android.internal.R.color.materialColorSecondaryContainer
                } else {
                    com.android.internal.R.color.materialColorSecondaryFixedDim
                },
            ),
        )
    }
    val backPillFg = remember(context, isDark) {
        Color(
            context.getColor(
                if (isDark) {
                    com.android.internal.R.color.materialColorOnSecondaryContainer
                } else {
                    com.android.internal.R.color.materialColorOnSecondaryFixed
                },
            ),
        )
    }
    // Exact BackPanel.kt drawMonochromeAviumOrb() RadialGradient stops:
    //   highlight = blend(bg, fg, 0.14), midtone = blend(bg, fg, 0.32), shadow = blend(bg, fg, 0.54)
    val orbHighlight = remember(backPillBg, backPillFg) { lerp(backPillBg, backPillFg, 0.14f) }
    val orbMidtone = remember(backPillBg, backPillFg) { lerp(backPillBg, backPillFg, 0.32f) }
    val orbShadow = remember(backPillBg, backPillFg) { lerp(backPillBg, backPillFg, 0.54f) }

    // Real SidebarPanelView collapsed pill tint (PILL_ALPHA = 0xCC ≈ 0.80)
    val sidebarPillBg = if (isDark) Color(0xCC242629) else Color(0xD8FFFFFF)
    val sidebarPillStroke = if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)
    val sidebarIconTint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.24f)
    val sidebarGridTint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)

    val phoneBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val phoneBorder = MaterialTheme.colorScheme.outlineVariant
    val navBarColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f)

    // 1:1 Animation states matching real BackPanelController + SidebarPanelView:
    //   entryToActive: 0 -> 1 (droplet emerges from edge -> 48x48dp circle)
    //   stretchProg:   0 -> 1 (pulls horizontally toward triggerDistanceDp: 48->60dp, margin 14->18dp)
    //   orbProgress:   0 -> 1 (BackPanel.sidebarOrbProgress spring 380/0.74: arrow -> Avium orb)
    //   orbPopScale:   1 -> pop -> 1 (BackPanel.popScale(2.2f))
    //   pillAlpha:     1 -> 0 (dismiss pill when sidebar opens)
    //   panelSlide:    0 -> 1 (SidebarPanelView.markShown 420ms HarmonySpringInterpolator)
    //   panelAlpha:    1 -> 0.15 (SidebarPanelView.animateDismiss 210ms Decelerate)
    val entryToActive = remember { Animatable(0f) }
    val stretchProg = remember { Animatable(0f) }
    val orbProgress = remember { Animatable(0f) }
    val orbPopScale = remember { Animatable(1f) }
    val pillAlpha = remember { Animatable(0f) }
    val panelSlide = remember { Animatable(0f) }
    val panelAlpha = remember { Animatable(0f) }
    var activeOnLeft by remember { mutableStateOf(selectedSide != SmartSidebarConfig.SIDE_RIGHT) }

    val holdDurationMs = holdDelayMs.roundToInt().coerceIn(
        SmartSidebarConfig.MIN_HOLD_DELAY_MS,
        SmartSidebarConfig.MAX_HOLD_DELAY_MS,
    )
    // Scale stretch travel slightly with user's configured trigger distance (24..120 dp)
    val stretchScale = 0.55f + normalizedDistance * 0.85f

    LaunchedEffect(selectedSide, holdDurationMs, gestureEnabled) {
        entryToActive.snapTo(0f)
        stretchProg.snapTo(0f)
        orbProgress.snapTo(0f)
        orbPopScale.snapTo(1f)
        pillAlpha.snapTo(0f)
        panelSlide.snapTo(0f)
        panelAlpha.snapTo(0f)

        if (!gestureEnabled) {
            activeOnLeft = selectedSide != SmartSidebarConfig.SIDE_RIGHT
            return@LaunchedEffect
        }

        var nextLeft = selectedSide != SmartSidebarConfig.SIDE_RIGHT
        while (true) {
            activeOnLeft = nextLeft

            // 1. Edge swipe entry -> active pill (exact AOSP BackPanel motion)
            pillAlpha.snapTo(1f)
            entryToActive.animateTo(1f, tween(200, easing = FastOutSlowInEasing))
            stretchProg.animateTo(1f, tween(220, easing = FastOutSlowInEasing))

            // 2. Real hold delay pause (exact configured holdDurationMs)
            delay(holdDurationMs.toLong())

            // 3. Hold ready: arrow morphs into monochrome Avium orb (stiffness=380, damping=0.74) + popScale
            orbPopScale.snapTo(1.16f)
            orbProgress.animateTo(
                1f,
                spring(stiffness = 380f, dampingRatio = 0.74f),
            )
            orbPopScale.animateTo(
                1f,
                spring(stiffness = 420f, dampingRatio = 0.68f),
            )
            delay(180)

            // 4. Finger release: BackPanel fades out & real SidebarPanelView slides in (420ms HarmonySpring)
            pillAlpha.animateTo(0f, tween(130))
            panelAlpha.snapTo(1f)
            panelSlide.animateTo(1f, tween(420, easing = HarmonySidebarSpringEasing))

            // 5. Hold sidebar open briefly
            delay(950)

            // 6. Real SidebarPanelView.animateDismiss (210ms Decelerate + alpha -> 0.15)
            panelSlide.animateTo(0f, tween(210, easing = DecelerateEasing))
            panelAlpha.snapTo(0f)

            // Reset for next cycle
            entryToActive.snapTo(0f)
            stretchProg.snapTo(0f)
            orbProgress.snapTo(0f)
            orbPopScale.snapTo(1f)
            delay(380)

            if (selectedSide == SmartSidebarConfig.SIDE_BOTH) {
                nextLeft = !nextLeft
            }
        }
    }

    val summaryRes = when (selectedSide) {
        SmartSidebarConfig.SIDE_LEFT -> R.string.gesture_preview_summary_left
        SmartSidebarConfig.SIDE_RIGHT -> R.string.gesture_preview_summary_right
        else -> R.string.gesture_preview_summary_both
    }

    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceBright,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(cardAlpha.coerceIn(0f, 1f))
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.gesture_preview_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                AnimatedContent(
                    targetState = summaryRes,
                    transitionSpec = { fadeIn(fastEffects) togetherWith fadeOut(fastEffects) },
                    label = "previewSummaryText",
                ) { resId ->
                    Text(
                        text = stringResource(resId),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Clean minimalist phone frame — zero fake wallpaper/cards, 100% real BackPanel & Sidebar animation
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = phoneBg,
                border = BorderStroke(1.5.dp, phoneBorder),
                modifier = Modifier
                    .width(72.dp)
                    .height(124.dp),
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    // Scale factor from a 392dp phone to miniature preview (boosted 1.5x for back pill clarity)
                    val phoneUnit = w / 392f
                    val pillScaleUnit = phoneUnit * 1.65f
                    val centerY = h * 0.50f

                    clipRect {
                        // Subtle bottom gesture bar only (minimal phone cue)
                        val barW = 22.dp.toPx()
                        val barH = 2.4.dp.toPx()
                        drawRoundRect(
                            color = navBarColor,
                            topLeft = Offset((w - barW) / 2f, h - 6.dp.toPx()),
                            size = Size(barW, barH),
                            cornerRadius = CornerRadius(barH / 2f, barH / 2f),
                        )

                        // 1. Real BackPanel.kt pill + arrow -> monochrome Avium orb morph
                        val pAlpha = pillAlpha.value.coerceIn(0f, 1f)
                        val eProg = entryToActive.value.coerceIn(0f, 1f)
                        val sProg = stretchProg.value.coerceIn(0f, 1f)
                        val orbP = orbProgress.value.coerceIn(0f, 1f)
                        val popS = orbPopScale.value

                        if (pAlpha > 0.01f && eProg > 0.01f) {
                            // Exact AOSP dimens.xml interpolation:
                            //   entry (width=0..48, height=48, margin=4) -> active (48x48, margin=14)
                            //   active -> stretch (width=48->60, margin=14->18, scaled by triggerDistanceDp)
                            val activeW = 48f * eProg
                            val stretchExtraW = 12f * sProg * stretchScale * (1f - orbP * 0.65f)
                            val pillW = (activeW + stretchExtraW) * pillScaleUnit * popS
                            val pillH = 48f * pillScaleUnit * popS
                            val marginPx = (4f + 10f * eProg + 5f * sProg * stretchScale) * pillScaleUnit

                            val pillLeft = if (activeOnLeft) marginPx else w - marginPx - pillW
                            val pillTop = centerY - pillH / 2f
                            val pillCx = pillLeft + pillW / 2f

                            // Asymmetric entry corners -> full circle/capsule corners (exact EdgePanelParams)
                            val edgeCorner = (6f + 18f * eProg) * pillScaleUnit * popS
                            val farCorner = (10f + 14f * eProg) * pillScaleUnit * popS
                            val cornerR = minOf((edgeCorner + farCorner) / 2f, minOf(pillW, pillH) / 2f)

                            // Pill background (exact materialColorSecondaryFixedDim / SecondaryContainer)
                            drawRoundRect(
                                color = backPillBg.copy(alpha = pAlpha),
                                topLeft = Offset(pillLeft, pillTop),
                                size = Size(pillW, pillH),
                                cornerRadius = CornerRadius(cornerR, cornerR),
                            )

                            // Back arrow fading & shrinking out (exact BackPanel.kt lines 534-565: orbP 0.0 -> 0.55)
                            if (orbP < 0.60f && eProg > 0.25f) {
                                val arrowFade = (1f - orbP / 0.55f).coerceIn(0f, 1f) *
                                    ((eProg - 0.25f) / 0.75f).coerceIn(0f, 1f)
                                val arrowScale = 1f - 0.45f * (1f - arrowFade)
                                val dx = 6.4f * pillScaleUnit * arrowScale
                                val dy = 7.2f * pillScaleUnit * arrowScale
                                // Exact BackPanel.kt arrow: points inward away from edge (left -> '>', right -> '<'), height = 2*dy
                                val dir = if (activeOnLeft) 1f else -1f
                                val arrowPath = Path().apply {
                                    moveTo(pillCx - dir * dx * 0.5f, centerY - dy)
                                    lineTo(pillCx + dir * dx * 0.5f, centerY)
                                    lineTo(pillCx - dir * dx * 0.5f, centerY + dy)
                                }
                                drawPath(
                                    path = arrowPath,
                                    color = backPillFg.copy(alpha = arrowFade * pAlpha),
                                    style = Stroke(
                                        width = 2.2f * pillScaleUnit,
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round,
                                    ),
                                )
                            }

                            // Exact BackPanel.kt drawMonochromeAviumOrb() (orbP 0.18 -> 1.0)
                            if (orbP > 0.18f) {
                                val reveal = ((orbP - 0.18f) / 0.82f).coerceIn(0f, 1f)
                                val orbScale = 0.35f + 0.65f * reveal
                                val pillMinDim = minOf(pillW, pillH)
                                val outerR = (pillMinDim * 0.27f).coerceAtLeast(1f) * orbScale
                                val innerR = outerR * 0.74f
                                val orbAlpha = (pAlpha * reveal).coerceIn(0f, 1f)

                                // Solid outer circle (fgColor at 235/255 alpha)
                                drawCircle(
                                    color = backPillFg.copy(alpha = orbAlpha * (235f / 255f)),
                                    radius = outerR,
                                    center = Offset(pillCx, centerY),
                                )
                                // Luminous 0.74R inner sphere with exact upper-right RadialGradient
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colorStops = arrayOf(
                                            0.0f to orbHighlight.copy(alpha = orbAlpha),
                                            0.62f to orbMidtone.copy(alpha = orbAlpha),
                                            1.0f to orbShadow.copy(alpha = orbAlpha),
                                        ),
                                        center = Offset(
                                            pillCx + innerR * 0.22f,
                                            centerY - innerR * 0.22f,
                                        ),
                                        radius = (innerR * 1.35f).coerceAtLeast(1f),
                                    ),
                                    radius = innerR,
                                    center = Offset(pillCx, centerY),
                                )
                            }
                        }

                        // 2. Real SidebarPanelView collapsed pill sliding in with HarmonySpringInterpolator
                        val pSlide = panelSlide.value
                        val pVisAlpha = panelAlpha.value.coerceIn(0f, 1f)
                        if (pVisAlpha > 0.01f && pSlide > -0.05f) {
                            // Exact SidebarPanelView proportions (64dp wide, 16dp edge margin, 20dp corner radius)
                            val dockW = 64f * phoneUnit * 1.25f
                            val dockH = h * 0.64f
                            val dockTop = (h - dockH) / 2f
                            val restingMargin = 16f * phoneUnit
                            val offscreenX = if (activeOnLeft) -dockW - 4f else w + 4f
                            val restingX = if (activeOnLeft) restingMargin else w - restingMargin - dockW
                            val dockX = offscreenX + (restingX - offscreenX) * pSlide
                            val dockCorner = dockW * (20f / 64f)

                            // Fade follows real animateDismiss alpha when sliding out
                            val effectiveAlpha = (pVisAlpha * (0.15f + 0.85f * pSlide.coerceIn(0f, 1f))).coerceIn(0f, 1f)

                            // Frosted pill surface
                            drawRoundRect(
                                color = sidebarPillBg.copy(alpha = sidebarPillBg.alpha * effectiveAlpha),
                                topLeft = Offset(dockX, dockTop),
                                size = Size(dockW, dockH),
                                cornerRadius = CornerRadius(dockCorner, dockCorner),
                            )
                            drawRoundRect(
                                color = sidebarPillStroke.copy(alpha = sidebarPillStroke.alpha * effectiveAlpha),
                                topLeft = Offset(dockX, dockTop),
                                size = Size(dockW, dockH),
                                cornerRadius = CornerRadius(dockCorner, dockCorner),
                                style = Stroke(width = 0.8.dp.toPx()),
                            )

                            // 5 clean minimalist app icon slots + bottom 2x2 all-apps grid icon (real SidebarPanelView!)
                            val iconS = dockW * (40f / 64f)
                            val iconX = dockX + (dockW - iconS) / 2f
                            val totalSlots = 6
                            val innerPad = dockW * 0.22f
                            val availH = dockH - innerPad * 2f
                            val stepY = (availH - iconS) / (totalSlots - 1).toFloat()

                            for (i in 0 until 5) {
                                val iy = dockTop + innerPad + i * stepY
                                drawRoundRect(
                                    color = sidebarIconTint.copy(alpha = sidebarIconTint.alpha * effectiveAlpha),
                                    topLeft = Offset(iconX, iy),
                                    size = Size(iconS, iconS),
                                    cornerRadius = CornerRadius(iconS * 0.28f, iconS * 0.28f),
                                )
                            }

                            // Bottom 2x2 "All apps" button matching SidebarPanelView's fixed bottom action button
                            val gridTop = dockTop + innerPad + 5 * stepY + iconS * 0.14f
                            val gridLeft = iconX + iconS * 0.14f
                            val cellS = iconS * 0.30f
                            val cellGap = iconS * 0.12f
                            for (r in 0 until 2) {
                                for (c in 0 until 2) {
                                    drawRoundRect(
                                        color = sidebarGridTint.copy(alpha = sidebarGridTint.alpha * effectiveAlpha),
                                        topLeft = Offset(
                                            gridLeft + c * (cellS + cellGap),
                                            gridTop + r * (cellS + cellGap),
                                        ),
                                        size = Size(cellS, cellS),
                                        cornerRadius = CornerRadius(cellS * 0.3f, cellS * 0.3f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

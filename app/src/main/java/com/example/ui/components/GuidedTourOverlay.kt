package com.example.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.theme.CobaltContainer
import com.example.ui.theme.CobaltPrimary
import com.example.ui.theme.OnCobaltContainer

enum class TourTargetId {
    BRIDGE_STATUS,
    ENDPOINTS_PAIRING,
    PROMPT_BUILDER,
    CONNECT_IDE,
    QUICK_ACTIONS,
    GUIDED_READINESS,
    NAV_TABS
}

data class TourStep(
    val targetId: TourTargetId,
    val title: String,
    val description: String,
    val dashboardListIndex: Int?
)

@Stable
class TourBoundsRegistry {
    private val boundsMap = mutableStateMapOf<TourTargetId, Rect>()

    fun update(id: TourTargetId, rect: Rect) {
        if (rect.width > 0f && rect.height > 0f) {
            boundsMap[id] = rect
        }
    }

    fun get(id: TourTargetId): Rect? = boundsMap[id]
}

fun Modifier.tourTarget(
    registry: TourBoundsRegistry,
    targetId: TourTargetId
): Modifier = this.onGloballyPositioned { coords ->
    registry.update(targetId, coords.boundsInRoot())
}

val defaultTourSteps = listOf(
    TourStep(
        targetId = TourTargetId.BRIDGE_STATUS,
        title = "1. Start Your Local Bridge",
        description = "Toggle DroidBridge ON to run the embedded WebSocket and MCP servers directly on your phone—no persistent ADB cable required.",
        dashboardListIndex = 0
    ),
    TourStep(
        targetId = TourTargetId.ENDPOINTS_PAIRING,
        title = "2. Live Endpoints & Pairing Code",
        description = "Tap any endpoint to copy it. Your IDE exchanges the 6-digit pairing code once for a persistent Bearer token stored locally.",
        dashboardListIndex = 0
    ),
    TourStep(
        targetId = TourTargetId.PROMPT_BUILDER,
        title = "3. Framework Preset & Agent Prompt",
        description = "Pick Kotlin, React Native, or Flutter, then copy the live Sample Agent Prompt. Paste it into Antigravity, Cursor, or OpenCode to connect and build automatically.",
        dashboardListIndex = 1
    ),
    TourStep(
        targetId = TourTargetId.CONNECT_IDE,
        title = "4. Connect Outbound (Wi-Fi or USB)",
        description = "Need the phone to initiate the link? Tap Connect IDE to auto-discover IDEs on Wi-Fi, enter a custom URL, or use USB adb reverse.",
        dashboardListIndex = 2
    ),
    TourStep(
        targetId = TourTargetId.QUICK_ACTIONS,
        title = "5. Mirror, Live Stage & App Control",
        description = "Start a Live Mirror stream (DBSF), open Live Stage for zero-rebuild instant UI previews, capture screenshots, or install & launch APKs.",
        dashboardListIndex = 4
    ),
    TourStep(
        targetId = TourTargetId.GUIDED_READINESS,
        title = "6. Guided Device Permissions",
        description = "Enable Install Unknown Apps, Accessibility (for AI tap/swipe/key injection), Screen Capture, and optional ADB READ_LOGS for cross-app Logcat.",
        dashboardListIndex = 3
    ),
    TourStep(
        targetId = TourTargetId.NAV_TABS,
        title = "7. Stage, Logs, Device & Settings",
        description = "Switch to Stage for instant IDE-pushed UI previews, Logs for framework-filtered output, Device for RAM/CPU/frame metrics, and Settings for the MCP Inspector.",
        dashboardListIndex = null
    )
)

@Composable
fun GuidedTourOverlay(
    steps: List<TourStep>,
    currentStepIndex: Int,
    registry: TourBoundsRegistry,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onDismiss: () -> Unit
) {
    val step = steps.getOrNull(currentStepIndex) ?: return
    val rawRect = registry.get(step.targetId)
    val density = LocalDensity.current
    val paddingPx = with(density) { 8.dp.toPx() }
    val cornerPx = with(density) { 16.dp.toPx() }

    val targetRect = rawRect?.let {
        Rect(
            left = (it.left - paddingPx).coerceAtLeast(0f),
            top = (it.top - paddingPx).coerceAtLeast(0f),
            right = it.right + paddingPx,
            bottom = it.bottom + paddingPx
        )
    }

    val animAlpha by animateFloatAsState(
        targetValue = 1f,
        animationSpec = tween(250),
        label = "tour_scrim_alpha"
    )

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .testTag("guided_tour_overlay")
    ) {
        val screenHeightPx = with(density) { maxHeight.toPx() }

        // Scrim with true BlendMode.Clear cutout
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        ) {
            drawRect(color = Color(0xBD0F172A).copy(alpha = 0.74f * animAlpha))
            if (targetRect != null) {
                drawRoundRect(
                    color = Color.Transparent,
                    topLeft = Offset(targetRect.left, targetRect.top),
                    size = Size(targetRect.width, targetRect.height),
                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                    blendMode = BlendMode.Clear
                )
                drawRoundRect(
                    color = CobaltPrimary,
                    topLeft = Offset(targetRect.left, targetRect.top),
                    size = Size(targetRect.width, targetRect.height),
                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                    style = Stroke(width = 2.5.dp.toPx())
                )
            }
        }

        // Place tooltip in opposite half from the highlighted element so nothing is obscured
        val showTooltipAtTop = if (targetRect != null) {
            targetRect.center.y > screenHeightPx * 0.48f
        } else {
            false
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 16.dp, vertical = 16.dp),
            contentAlignment = if (showTooltipAtTop) Alignment.TopCenter else Alignment.BottomCenter
        ) {
            Surface(
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .testTag("tour_tooltip_card"),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shadowElevation = 10.dp
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(CobaltContainer)
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "Step ${currentStepIndex + 1} of ${steps.size}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = OnCobaltContainer
                            )
                        }
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("tour_skip_btn")
                        ) {
                            Text("Skip Tour")
                        }
                    }

                    Text(
                        text = step.title,
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = step.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(Modifier.height(2.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (currentStepIndex > 0) {
                            OutlinedButton(
                                onClick = onPrevious,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("tour_back_btn")
                            ) {
                                Text("Back")
                            }
                        }
                        Button(
                            onClick = if (currentStepIndex == steps.lastIndex) onDismiss else onNext,
                            modifier = Modifier
                                .weight(1.4f)
                                .minimumInteractiveComponentSize()
                                .testTag("tour_next_btn"),
                            colors = ButtonDefaults.buttonColors(containerColor = CobaltPrimary)
                        ) {
                            Text(if (currentStepIndex == steps.lastIndex) "Finish Tour" else "Next")
                        }
                    }
                }
            }
        }
    }
}

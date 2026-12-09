package com.voicerewriter

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voicerewriter.ui.MarkLight
import com.voicerewriter.ui.Mulish
import com.voicerewriter.ui.DuskBrush
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class AppTab { HOME, SETTINGS }

/** Where the bottom bar's buttons go, shared by every screen that shows it. */
object AppNav {
    fun talk(context: Context) {
        context.startActivity(Intent(context, RewriteActivity::class.java).putExtra(RewriteActivity.EXTRA_AUTO_RECORD, true))
    }

    /** Back to the Home already underneath (or a new one), closing the screen we're on. */
    fun home(activity: Activity) {
        activity.startActivity(
            Intent(activity, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        activity.finish()
    }
}

/**
 * Material-3 style bottom nav (Home · Talk · Settings). Tapping the tab you're on does nothing but
 * the haptic tick.
 */
@Composable
fun AppBottomBar(selected: AppTab, onHome: () -> Unit, onTalk: () -> Unit, onSettings: () -> Unit) {
    // Light tap feedback so the bar feels physical. VIRTUAL_KEY is the standard
    // "button press" haptic and respects the system's touch-feedback setting.
    val view = LocalView.current
    fun haptic() = view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    // Plain Box (not Surface) so the raised Talk FAB can overflow above the bar without being clipped.
    Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outline))
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(14.dp, 8.dp, 14.dp, 12.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            val home = selected == AppTab.HOME
            NavItem(label = tr("Home"), selected = home, onClick = { haptic(); if (!home) onHome() }) {
                Icon(
                    if (home) Icons.Filled.Home else Icons.Outlined.Home,
                    contentDescription = null,
                    tint = if (home) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
            // Talk (raised FAB)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.offset(y = (-18).dp).size(58.dp).clip(CircleShape).background(DuskBrush)
                        .clickable { haptic(); onTalk() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(R.drawable.ic_mark), null, tint = MarkLight,
                        modifier = Modifier.size(30.dp))
                }
                Text(tr("Talk"), fontFamily = Mulish, fontWeight = FontWeight.SemiBold, fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.offset(y = (-12).dp))
            }
            val settings = selected == AppTab.SETTINGS
            NavItem(label = tr("Settings"), selected = settings, onClick = { haptic(); if (!settings) onSettings() }) {
                Icon(painterResource(R.drawable.ic_settings_lines), null,
                    tint = if (settings) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp))
            }
        }
    }
}

private val NAV_TAB_WIDTH = 88.dp
private val NAV_INDICATOR_WIDTH = 64.dp
private val NAV_INDICATOR_HEIGHT = 32.dp
private val NAV_INDICATOR_SHAPE = RoundedCornerShape(16.dp)

@Composable
private fun NavItem(label: String, selected: Boolean, onClick: () -> Unit, icon: @Composable () -> Unit) {
    // 터치 판정은 라벨 포함 88dp 영역을 유지하되, 리플 강조는 선택 상태 알약(64×32dp)과
    // 정확히 같은 크기·모양으로 맞춰 터치 시 이중 사각형처럼 어긋나 보이지 않게 한다.
    val interactionSource = remember { MutableInteractionSource() }
    val density = LocalDensity.current
    val indicatorOffset = remember(density) {
        with(density) { Offset(((NAV_TAB_WIDTH - NAV_INDICATOR_WIDTH) / 2).toPx(), 0f) }
    }
    val indicatorInteractions = remember(interactionSource, indicatorOffset) {
        OffsetInteractionSource(interactionSource, indicatorOffset)
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .width(NAV_TAB_WIDTH)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            ),
    ) {
        Box(
            Modifier
                .width(NAV_INDICATOR_WIDTH)
                .height(NAV_INDICATOR_HEIGHT)
                .clip(NAV_INDICATOR_SHAPE)
                .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else Color.Transparent)
                .indication(indicatorInteractions, LocalIndication.current),
            contentAlignment = Alignment.Center,
        ) { icon() }
        Text(
            label,
            fontFamily = Mulish,
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.sp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 바깥 탭 영역의 터치 좌표를 안쪽 선택 알약 좌표계로 보정해 리플 시작점이 치우치지 않게 한다. */
private class OffsetInteractionSource(
    underlying: InteractionSource,
    private val delta: Offset,
) : InteractionSource {
    private val mapped = mutableMapOf<PressInteraction.Press, PressInteraction.Press>()
    override val interactions: Flow<Interaction> = underlying.interactions.map { interaction ->
        when (interaction) {
            is PressInteraction.Press -> PressInteraction.Press(interaction.pressPosition - delta).also {
                mapped[interaction] = it
            }
            is PressInteraction.Cancel -> PressInteraction.Cancel(mapped.remove(interaction.press) ?: interaction.press)
            is PressInteraction.Release -> PressInteraction.Release(mapped.remove(interaction.press) ?: interaction.press)
            else -> interaction
        }
    }
}

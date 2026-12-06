package com.voicerewriter

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Lets the bubble be started/stopped without the UI — handy for testing
 * (`adb shell am broadcast -a com.voicerewriter.START_BUBBLE -n com.voicerewriter/.BubbleControlReceiver`)
 * and reusable later for a Quick Settings tile or automation.
 */
class BubbleControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        // Routed through SetupUtils so these behave exactly like the in-app toggle, including
        // persisting the on/off state that BootReceiver reads.
        // 명시적으로 허용된 START/STOP 액션 외의 알 수 없거나 null 인텐트는 무시한다.
        when (intent?.action) {
            ACTION_START_BUBBLE -> SetupUtils.startBubble(context)
            ACTION_STOP_BUBBLE -> SetupUtils.stopBubble(context)
            else -> return
        }
    }

    companion object {
        const val ACTION_START_BUBBLE = "com.voicerewriter.START_BUBBLE"
        const val ACTION_STOP_BUBBLE = "com.voicerewriter.STOP_BUBBLE"
    }
}

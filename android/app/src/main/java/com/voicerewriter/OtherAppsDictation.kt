package com.voicerewriter

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * 설정의 "다른 앱에서 받아쓰기" 스위치. 저장하는 값은 [SoksakRecognitionService] 구성요소의 켜짐 상태 하나다:
 * 꺼져 있으면 다른 앱에게는 그 서비스가 없는 것으로 보여 부를 길이 없다.
 */
internal object OtherAppsDictation {
    /** 매니페스트에 꺼 둔 채로 싣는다. 그래서 한 번도 고른 적이 없는 상태(DEFAULT)는 꺼짐이다. */
    fun isOn(state: Int): Boolean = state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    fun isOn(ctx: Context): Boolean = isOn(ctx.packageManager.getComponentEnabledSetting(component(ctx)))

    fun set(ctx: Context, on: Boolean) {
        val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        // DONT_KILL_APP: 없으면 스위치를 누르는 순간 설정 화면째 앱이 죽는다.
        ctx.packageManager.setComponentEnabledSetting(component(ctx), state, PackageManager.DONT_KILL_APP)
    }

    private fun component(ctx: Context) = ComponentName(ctx, SoksakRecognitionService::class.java)
}

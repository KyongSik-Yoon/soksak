package com.voicerewriter

import android.app.Application
import android.os.Build
import com.voicerewriter.patch.CodePatchRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 프로세스 기동 시점에 저장된 UI 언어([Settings.uiLanguage])를 [I18n.mode]에 동기화한다.
 * 부팅·위젯·잠금화면·백그라운드 서비스처럼 HomeActivity/SettingsActivity를 거치지 않는 진입점에서도
 * 일관된 번역 언어를 보장한다.
 */
class SoksakApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun isAuxProcess(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            CodePatchRuntime.isAuxiliaryProcess(getProcessName())

    override fun onCreate() {
        super.onCreate()
        // 보조 프로세스(:restart)에서는 DataStore 다중 프로세스 충돌을 피하기 위해 열지 않는다.
        if (isAuxProcess()) {
            return
        }
        appScope.launch {
            runCatching {
                val repo = SettingsRepository(applicationContext)
                val initial = repo.get().uiLanguage
                if (I18n.mode != initial) I18n.mode = initial
                repo.settings.collect { s ->
                    if (I18n.mode != s.uiLanguage) I18n.mode = s.uiLanguage
                }
            }
        }
    }

    /** 프로세스 메모리 압박 시 보조 프로세스를 제외하고 중앙 회수 정책으로 위임한다. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (isAuxProcess()) return
        OnDeviceStt.onTrimMemory(level)
    }
}

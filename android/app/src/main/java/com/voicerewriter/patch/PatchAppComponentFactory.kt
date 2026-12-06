package com.voicerewriter.patch

import android.annotation.SuppressLint
import android.app.Application
import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.CoreComponentFactory

/**
 * Android 10+(API 29) 공식 [instantiateClassLoader] 훅으로 검증된 코드 패치 DEX를 주입한다.
 *
 * 어떤 컴포넌트(Activity·Service·AccessibilityService·Widget·Receiver)보다 먼저 실행되며,
 * 패치가 없거나 검증에 실패하면 원본 APK 클래스로더를 그대로 반환한다.
 */
@RequiresApi(Build.VERSION_CODES.P)
@SuppressLint("RestrictedApi")
class PatchAppComponentFactory : CoreComponentFactory() {

    override fun instantiateClassLoader(cl: ClassLoader, aInfo: ApplicationInfo): ClassLoader {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !CodePatchRuntime.isSupported) {
            return super.instantiateClassLoader(cl, aInfo)
        }
        return CodePatchRuntime.bootstrapClassLoader(cl, aInfo)
    }

    override fun instantiateApplication(cl: ClassLoader, className: String): Application {
        if (CodePatchRuntime.isSupported) {
            CodePatchRuntime.onApplicationCreated()
        }
        return super.instantiateApplication(cl, className)
    }
}

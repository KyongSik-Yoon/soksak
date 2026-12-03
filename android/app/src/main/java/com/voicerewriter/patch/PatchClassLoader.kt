package com.voicerewriter.patch

import android.os.Build
import android.util.Log
import dalvik.system.InMemoryDexClassLoader
import dalvik.system.PathClassLoader
import java.io.File
import java.nio.ByteBuffer

/**
 * 동적 코드 패치(`patch.dex`)로 교체할 클래스와 APK 원본에 고정할 클래스의 경계.
 *
 * - 교체 대상: `com.voicerewriter.*` 앱 Kotlin 코드 전체
 * - 원본 고정: 부트스트랩(`com.voicerewriter.patch.*`), 리소스(`R`/`R$*`), `BuildConfig`,
 *   외부 라이브러리·AndroidX·JNI 패키지(`com.k2fsa.*`, `com.whispercpp.*` 등)
 */
object PatchClassRouting {

    private const val APP_PREFIX = "com.voicerewriter."
    private const val BOOTSTRAP_PREFIX = "com.voicerewriter.patch."

    fun isPatchable(className: String): Boolean {
        if (!className.startsWith(APP_PREFIX)) return false
        if (className.startsWith(BOOTSTRAP_PREFIX)) return false
        if (className == "com.voicerewriter.R" || className.startsWith("com.voicerewriter.R$")) return false
        if (className == "com.voicerewriter.BuildConfig") return false
        return true
    }
}

/**
 * 부모([base])에서 패치 대상 클래스를 숨겨 자식 DEX 클래스로더가 우선 로드하도록 만든다.
 * 리소스·네이티브·부트스트랩·외부 라이브러리는 그대로 [base]에 위임된다.
 */
internal class FilteredBaseClassLoader(base: ClassLoader) : ClassLoader(base) {
    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        if (PatchClassRouting.isPatchable(name)) {
            throw ClassNotFoundException(name)
        }
        return super.loadClass(name, resolve)
    }
}

internal object PatchClassLoaderFactory {
    private const val TAG = "CodePatch"

    fun create(
        dexFile: File,
        dexBytes: ByteArray,
        nativeLibraryDir: String?,
        base: ClassLoader,
    ): ClassLoader {
        val filteredParent = FilteredBaseClassLoader(base)
        // 주 경로: read-only PathClassLoader (nativeLibraryDir 공식 지원 + ART mmap).
        if (!dexFile.canWrite() || dexFile.setReadOnly()) {
            try {
                return PathClassLoader(dexFile.absolutePath, nativeLibraryDir, filteredParent)
            } catch (t: Throwable) {
                Log.w(TAG, "PathClassLoader failed; falling back to InMemoryDexClassLoader", t)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return InMemoryDexClassLoader(ByteBuffer.wrap(dexBytes), filteredParent)
        }
        return base
    }
}

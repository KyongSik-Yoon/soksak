package com.voicerewriter.patch

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process

/**
 * ProcessPhoenix 방식의 재시작 전용 투명 액티비티(`android:process=":restart"`).
 *
 * 메인 프로세스가 자기 자신을 종료하기 전에 런처 액티비티를 띄우면 새 액티비티도 이전
 * 프로세스 안에서 시작돼 함께 종료된다. 별도 프로세스인 이 액티비티가 포그라운드에 올라온 뒤
 * 이전 메인 프로세스를 종료하고 런처 액티비티를 다시 열면, Android 14+ 백그라운드 시작 제한에
 * 걸리지 않고 새 프로세스에서 검증된 `patch.dex`가 로드된다.
 */
class PatchRestartActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }

        val mainPid = intent.getIntExtra(EXTRA_MAIN_PID, -1)
        if (mainPid > 0 && mainPid != Process.myPid()) {
            Process.killProcess(mainPid)
        }

        val handler = Handler(Looper.getMainLooper())
        handler.postDelayed({
            val launch = packageManager.getLaunchIntentForPackage(packageName)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            if (launch != null) {
                runCatching { startActivity(launch) }
            }
            finish()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
            handler.postDelayed({
                Process.killProcess(Process.myPid())
            }, 300L)
        }, 150L)
    }

    companion object {
        private const val EXTRA_MAIN_PID = "main_pid"
        const val PROCESS_SUFFIX = ":restart"

        fun trigger(context: Context) {
            val app = context.applicationContext
            val intent = Intent(app, PatchRestartActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra(EXTRA_MAIN_PID, Process.myPid())
            app.startActivity(intent)
        }
    }
}

package com.voicerewriter

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import androidx.annotation.RequiresApi

/**
 * 빠른 설정(Quick Settings) 타일: 알림창에서 속삭 플로팅 버블을 바로 켜고 끈다.
 * 앱이나 버블 드래그 종료로 상태가 바뀌면 [requestRefresh]를 통해 타일 상태를 동기화한다.
 */
@RequiresApi(Build.VERSION_CODES.N)
class BubbleTileService : TileService() {

    companion object {
        private const val TAG = "BubbleTileService"

        /** 버블 서비스 시작·종료 시 시스템에 퀵 설정 타일 상태 재조회를 요청한다. */
        fun requestRefresh(context: Context) {
            runCatching {
                val app = context.applicationContext
                requestListeningState(app, ComponentName(app, BubbleTileService::class.java))
            }
        }
    }

    override fun onTileAdded() {
        super.onTileAdded()
        refreshTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val active = BubbleService.isRunning || BubblePrefs.enabled(this)
        if (active) {
            SetupUtils.stopBubble(this)
            updateTile(active = false)
            return
        }
        if (!SetupUtils.canDrawOverlays(this)) {
            openActivity(SetupUtils.overlaySettingsIntent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            updateTile(active = false)
            return
        }
        val started = runCatching { SetupUtils.startBubble(this) }
            .onFailure { Log.w(TAG, "버블 서비스 시작 실패", it) }
            .isSuccess
        if (!started) {
            openActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        updateTile(active = started)
    }

    private fun refreshTile() {
        updateTile(active = BubbleService.isRunning || BubblePrefs.enabled(this))
    }

    private fun updateTile(active: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = tileLabel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (active) tr("On") else tr("Off")
        }
        tile.updateTile()
    }

    private fun tileLabel(): String {
        val label = tr("Soksak bubble")
        return if (label == "Soksak bubble" && I18n.korean) "속삭 버블" else label
    }

    private fun openActivity(intent: Intent) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this,
                    0,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }
    }
}

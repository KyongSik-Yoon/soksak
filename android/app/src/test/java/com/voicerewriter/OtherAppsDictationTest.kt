package com.voicerewriter

import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Test

class OtherAppsDictationTest {
    /** 새로 깔았거나 업데이트만 한 폰에서는 꺼져 있어야 한다: 사용자가 켠 적이 없으면 다른 앱이 부를 수 없다. */
    @Test fun neverChosenMeansOff() {
        assertEquals(false, OtherAppsDictation.isOn(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT))
    }

    @Test fun onlyAnExplicitEnableIsOn() {
        assertEquals(true, OtherAppsDictation.isOn(PackageManager.COMPONENT_ENABLED_STATE_ENABLED))
        assertEquals(false, OtherAppsDictation.isOn(PackageManager.COMPONENT_ENABLED_STATE_DISABLED))
        assertEquals(false, OtherAppsDictation.isOn(PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER))
    }
}

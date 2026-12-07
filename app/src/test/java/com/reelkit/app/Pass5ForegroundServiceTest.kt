package com.reelkit.app

import android.content.pm.ServiceInfo
import com.reelkit.app.service.resolveForegroundServiceType
import org.junit.Assert.assertEquals
import org.junit.Test

class Pass5ForegroundServiceTest {
    @Test fun foregroundServiceTypeMatchesPlatformSupport() {
        listOf(26, 28).forEach { sdk ->
            assertEquals("SDK $sdk", 0, resolveForegroundServiceType(sdk))
        }
        listOf(29, 34).forEach { sdk ->
            assertEquals("SDK $sdk", ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, resolveForegroundServiceType(sdk))
        }
        listOf(35, 36, 37).forEach { sdk ->
            assertEquals("SDK $sdk", ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING, resolveForegroundServiceType(sdk))
        }
    }
}

package com.nutrirecorder.app.backup

import org.junit.Assert.assertEquals
import org.junit.Test

class WebDavClientTest {
    @Test fun appendsAppFolderToRoot() {
        assertEquals("https://dav.jianguoyun.com/dav/NutriRecorder/", WebDavClient.appFolderUrl("https://dav.jianguoyun.com/dav/"))
        assertEquals("https://dav.jianguoyun.com/dav/NutriRecorder/", WebDavClient.appFolderUrl(" https://dav.jianguoyun.com/dav "))
    }

    @Test fun keepsUrlThatAlreadyPointsAtAppFolder() {
        assertEquals("https://x.org/files/me/NutriRecorder/", WebDavClient.appFolderUrl("https://x.org/files/me/NutriRecorder"))
        assertEquals("https://x.org/files/me/nutrirecorder/", WebDavClient.appFolderUrl("https://x.org/files/me/nutrirecorder/"))
    }

    @Test fun nestsInsideAnOlderBackupFolder() {
        assertEquals("https://x.org/dav/HealthAnalyzer/NutriRecorder/", WebDavClient.appFolderUrl("https://x.org/dav/HealthAnalyzer/"))
    }
}

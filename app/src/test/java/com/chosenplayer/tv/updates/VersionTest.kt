package com.chosenplayer.tv.updates

import com.chosenplayer.tv.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionTest {
    @Test
    fun comparesNumbersAndNotText() {
        assertTrue(ApkUpdateService.compareVersions("v2.13", "2.12") > 0)
        assertTrue(ApkUpdateService.compareVersions("2.9", "2.13") < 0)
        assertEquals(0, ApkUpdateService.compareVersions("v2.13.0", "2.13"))
        assertEquals(0, ApkUpdateService.compareVersions("2.13-beta", "2.13"))
    }

    @Test
    fun updatesDoNotComeFromTheWindowsRepository() {
        assertNotEquals("therealpuglatz/chosen-player", BuildConfig.UPDATE_REPOSITORY)
        assertTrue(BuildConfig.UPDATE_REPOSITORY.count { it == '/' } == 1)
    }
}

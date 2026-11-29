package com.owlynights.mihonlift

import com.owlynights.mihonlift.update.ReleaseInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseInfoTest {
    @Test
    fun comparesVersions() {
        assertTrue(ReleaseInfo.isNewer("0.2.0", "0.1.0"))
        assertTrue(ReleaseInfo.isNewer("v1.10.0", "1.9.9"))
        assertTrue(ReleaseInfo.isNewer("1.0", "0.9.9"))
        assertFalse(ReleaseInfo.isNewer("0.2.0", "0.2.0"))
        assertFalse(ReleaseInfo.isNewer("0.1.9", "0.2.0"))
        assertFalse(ReleaseInfo.isNewer("not-a-version", "0.1.0"))
        assertEquals(listOf(1, 2, 0), ReleaseInfo.parseVersion("v1.2-beta"))
        assertNull(ReleaseInfo.parseVersion("1.2.3.4"))
    }

    @Test
    fun parsesTheWorkflowsReleaseAssets() {
        val json = """
            {"tag_name":"v0.2.0","body":"Notes","html_url":"https://github.com/o/r/releases/tag/v0.2.0",
             "assets":[
               {"name":"MihonLift-0.2.0.apk.sha256","browser_download_url":"https://x/sha","size":80},
               {"name":"MihonLift-0.2.0.apk","browser_download_url":"https://x/apk","size":123456}
             ]}
        """.trimIndent()
        val r = ReleaseInfo.parseRelease(json)!!
        assertEquals("0.2.0", r.version)
        assertEquals("MihonLift-0.2.0.apk", r.apkName)
        assertEquals("https://x/apk", r.apkUrl)
        assertEquals(123456L, r.apkSize)
        assertEquals("https://x/sha", r.sha256Url)
        assertEquals("Notes", r.notes)
    }

    @Test
    fun releaseWithoutApkIsIgnored() {
        assertNull(ReleaseInfo.parseRelease("""{"tag_name":"v1.0.0","assets":[{"name":"notes.txt","browser_download_url":"u","size":1}]}"""))
    }
}

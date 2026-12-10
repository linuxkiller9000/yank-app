package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The delta path only works if the release feed's asset names are read exactly:
 * a patch is useless if it is not matched to the build that is installed.
 */
@RunWith(RobolectricTestRunner::class)
class UpdateCheckerTest {

    private val feed = """
        [
          {
            "tag_name": "snapshot-0.3.12",
            "prerelease": true,
            "body": "snapshot",
            "assets": [
              {"name": "yank-0.3.12-snapshot-arm64.apk", "size": 7452018, "browser_download_url": "https://example.test/snap-arm64.apk"},
              {"name": "delta-0.3.11-snapshot.1-to-0.3.12-snapshot.1-arm64.patch", "size": 467310, "browser_download_url": "https://example.test/snap.patch"}
            ]
          },
          {
            "tag_name": "v0.4.0",
            "prerelease": false,
            "body": "stable",
            "assets": [
              {"name": "yank-0.4.0-armeabi-v7a.apk", "size": 7401894, "browser_download_url": "https://example.test/v7.apk"},
              {"name": "yank-0.4.0-arm64-v8a.apk", "size": 7452006, "browser_download_url": "https://example.test/arm64.apk"},
              {"name": "delta-0.3.6-to-0.4.0-arm64.patch", "size": 903614, "browser_download_url": "https://example.test/delta.patch"}
            ]
          }
        ]
    """.trimIndent()

    @Test
    fun readsBothChannelsAndPrefersTheArm64Apk() {
        val releases = UpdateChecker.parseReleases(feed)
        assertNotNull(releases)
        val list = releases!!
        assertEquals(2, list.size)
        val stable = list.first { !it.prerelease }
        val snapshot = list.first { it.prerelease }
        assertEquals("0.4.0", stable.version)
        assertEquals("https://example.test/arm64.apk", stable.apkUrl)
        assertEquals(7452006L, stable.sizeBytes)
        assertEquals("snapshot-0.3.12", snapshot.version)
    }

    @Test
    fun matchesAPatchToTheExactInstalledBuild() {
        val stable = UpdateChecker.parseReleases(feed)!!.first { !it.prerelease }
        assertEquals("https://example.test/delta.patch", stable.patchUrls["arm64:0.3.6"])
        // A build with no published patch simply gets no delta, never the wrong one.
        assertEquals(null, stable.patchUrls["arm64:0.3.5"])
        assertEquals(null, stable.patchUrls["armv7:0.3.6"])
    }

    @Test
    fun aPatchForAnotherAbiIsNotUsed() {
        val snapshot = UpdateChecker.parseReleases(feed)!!.first { it.prerelease }
        assertEquals(
            "https://example.test/snap.patch",
            snapshot.patchUrls["arm64:0.3.11-snapshot.1"]
        )
        assertTrue(snapshot.patchUrls.keys.none { it.startsWith("armv7:") })
    }
}

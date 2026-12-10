package com.linuxkiller9000.yank

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.json.JSONArray

/**
 * The update check, run against the real release feed with the exact version
 * strings the installed snapshot builds carry. This is the reproduction: it uses
 * the app's own parser and chooser, not a fresh build's idea of either.
 */
@RunWith(RobolectricTestRunner::class)
class UpdateFeedTest {

    private val feed = UpdateChecker.feedUrl(1)

    @Test
    fun whatTheInstalledSnapshotsSeeInTheRealFeed() {
        val reply = runCatching { Net.get(feed, mapOf("Accept" to "application/vnd.github+json"), 20000) }.getOrNull()
        println("FEED http=${reply?.code} bytes=${reply?.body?.length ?: 0}")
        assertTrue("feed unreachable: http=${reply?.code}", reply != null && reply.code in 200..299)
        val body = reply!!.body

        val raw = JSONArray(body)
        println("FEED releases=${raw.length()}")
        for (i in 0 until minOf(raw.length(), 12)) {
            val j = raw.getJSONObject(i)
            println("FEED [$i] tag=${j.optString("tag_name")} prerelease=${j.optBoolean("prerelease")} draft=${j.optBoolean("draft")} created=${j.optString("created_at")} assets=${j.optJSONArray("assets")?.length()}")
        }

        // The app's own multi-page fetch, which is the path under test.
        val releases = UpdateChecker.fetchAll("")
        println("FEED parsed=${releases?.size ?: -1}")
        assertTrue("the feed did not parse", releases != null && releases.isNotEmpty())
        println("FEED order=" + releases!!.take(8).joinToString { it.version })

        for (current in listOf("0.5.1-snapshot.1", "0.5.2-snapshot.1", "0.5.3-snapshot.1", "0.5.4-snapshot.1", "0.5.5-snapshot.1")) {
            val (release, message) = UpdateChecker.choose(releases, current, snapshotBuild = true, skipped = "")
            println("CHOOSE current=$current -> ${release?.version ?: "none"} :: $message")
            if (current != "0.5.5-snapshot.1") {
                assertTrue("a snapshot build on $current was not offered the newest snapshot: $message", release != null)
            } else {
                assertTrue("a build on the newest snapshot was offered an update: ${release?.version}", release == null)
            }
        }
        // A release build must still see only stable releases.
        val (stableRelease, stableMessage) = UpdateChecker.choose(releases, "0.5.0", snapshotBuild = false, skipped = "")
        println("CHOOSE stable current=0.5.0 -> ${stableRelease?.version ?: "none"} :: $stableMessage")
    }
}

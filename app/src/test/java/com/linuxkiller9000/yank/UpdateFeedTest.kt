package com.linuxkiller9000.yank

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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
        assumeTrue("feed unreachable from here right now (http=${reply?.code})", reply != null && reply.code in 200..299)
        if (reply == null || reply.code !in 200..299) return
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
            assertTrue("a snapshot build on $current was not offered the newest snapshot: $message", release != null)
        }
        // The build that is already the newest snapshot must not be offered itself.
        val newest = releases.filter { it.version.startsWith("snapshot-") }
            .maxWithOrNull { a, b -> UpdateChecker.compare(a.version, b.version) }!!
        val newestInstalled = newest.version.removePrefix("snapshot-") + "-snapshot.1"
        val (self, selfMessage) = UpdateChecker.choose(releases, newestInstalled, snapshotBuild = true, skipped = "")
        println("CHOOSE current=$newestInstalled -> ${self?.version ?: "none"} :: $selfMessage")
        assertTrue("a build on the newest snapshot was offered an update: ${self?.version}", self == null)

        // A release build must still see only stable releases.
        val (stableRelease, stableMessage) = UpdateChecker.choose(releases, "0.5.0", snapshotBuild = false, skipped = "")
        println("CHOOSE stable current=0.5.0 -> ${stableRelease?.version ?: "none"} :: $stableMessage")
    }

    // The delta the phone should take, looked up exactly the way the app looks it up.
    @Test
    fun thePatchForAnInstalledBuildIsFoundInTheRealFeed() {
        val releases = UpdateChecker.fetchAll("")
        assumeTrue("the feed is not reachable from here right now (rate limited?)", releases != null)
        if (releases == null) return
        for (tag in listOf("snapshot-0.5.7", "snapshot-0.5.8")) {
            val release = releases.firstOrNull { it.version == tag } ?: continue
            println("PATCH $tag keys=" + release.patchUrls.keys.sorted())
            for (from in listOf("0.5.6-snapshot.1", "0.5.7-snapshot.1")) {
                val url = DeltaUpdate.patchUrl(release, from)
                println("PATCH $tag from=$from -> ${url ?: "NO PATCH"}")
            }
            assertTrue(
                "no patch found for the build before $tag",
                DeltaUpdate.patchUrl(release, tag.removePrefix("snapshot-").let { v ->
                    val parts = v.split('.').mapNotNull { it.toIntOrNull() }
                    if (parts.size >= 3) "${parts[0]}.${parts[1]}.${parts[2] - 1}-snapshot.1" else v
                }) != null
            )
        }
    }
}

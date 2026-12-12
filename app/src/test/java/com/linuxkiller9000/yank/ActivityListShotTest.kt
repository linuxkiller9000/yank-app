package com.linuxkiller9000.yank

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatDelegate
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * The Activity card, drawn off-device with five downloads in the session.
 *
 * This exists because the last layout bug was invisible in code review and only showed on
 * a phone: five items in the count and one row on the screen. The check is the child count
 * of the list, and the picture is the evidence a person can look at.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w360dp-h760dp-xxhdpi")
class ActivityListShotTest {

    private val width = 1080

    @Test
    fun fiveDownloadsAreFiveRows() {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        Prefs(org.robolectric.RuntimeEnvironment.getApplication()).darkTheme = true
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()

        Engine.enqueue(listOf("https://www.youtube.com/watch?v=demo000001"), Engine.Mode.VIDEO)
        Engine.enqueue(listOf("https://www.instagram.com/reel/Detn5t1oZio/"), Engine.Mode.VIDEO)
        Engine.enqueue(listOf("https://www.tiktok.com/@someone/video/1"), Engine.Mode.VIDEO)
        Engine.enqueue(listOf("https://www.facebook.com/watch/?v=1"), Engine.Mode.VIDEO)
        Engine.enqueue(listOf("https://open.spotify.com/track/demo000005"), Engine.Mode.AUDIO)

        val items = Engine.snapshot()
        items.getOrNull(0)?.let {
            it.title = "The Shape That Exists Between Us"
            it.status = Engine.Status.SAVED
            it.progress = 100
            it.detail = "Saved · aria2c"
        }
        items.getOrNull(1)?.let {
            it.title = "Video by mohammadashraf____"
            it.status = Engine.Status.SAVED
            it.progress = 100
            it.detail = "Saved · direct"
        }
        items.getOrNull(2)?.let {
            it.title = "TikTok video"
            it.status = Engine.Status.SAVED
            it.progress = 100
            it.detail = "Saved · direct"
        }
        items.getOrNull(3)?.let {
            it.title = "664K views · 7.7K reactions"
            it.status = Engine.Status.SAVED
            it.progress = 100
            it.detail = "Saved · direct"
        }
        items.getOrNull(4)?.let {
            it.title = "Spotify link"
            it.status = Engine.Status.FAILED
            it.detail = "No good match for Blanco - Every Little Thing"
        }

        val refresh = MainActivity::class.java.getDeclaredMethod("refresh")
        refresh.isAccessible = true
        refresh.invoke(activity)

        val list = activity.findViewById<LinearLayout>(R.id.queue_list)
        println("ACTIVITY ROWS = " + list.childCount)
        assertEquals("every download in the session must be a row", 5, list.childCount)

        // Draw the whole page, not the phone's viewport, so every row is in the picture.
        val page = activity.findViewById<View>(R.id.page_queue)
        page.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val height = page.measuredHeight
        page.layout(0, 0, width, height)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        page.draw(Canvas(bitmap))
        val dir = File("/downloads/shots")
        dir.mkdirs()
        FileOutputStream(File(dir, "activity_five_downloads.png")).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        println("ACTIVITY SHOT /downloads/shots/activity_five_downloads.png ${width}x$height")
        runCatching { controller.pause().stop().destroy() }
    }
}

package com.linuxkiller9000.yank

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.appcompat.app.AppCompatDelegate
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w360dp-h760dp-xxhdpi")
class ScreenshotTest {

    private val width = 1080
    private val height = 2280

    private fun capture(view: View, name: String) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, width, height)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.TRANSPARENT)
        view.draw(canvas)
        val dir = File("/downloads/shots")
        dir.mkdirs()
        FileOutputStream(File(dir, "$name.png")).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private val controllers = mutableListOf<org.robolectric.android.controller.ActivityController<MainActivity>>()

    private fun launch(): MainActivity {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        controllers.add(controller)
        return controller.get()
    }

    @org.junit.After
    fun tearDown() {
        controllers.forEach { runCatching { it.pause().stop().destroy() } }
        controllers.clear()
    }

    @Test
    fun queueLightEmpty() {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
        val activity = launch()
        capture(activity.window.decorView, "queue_light_empty")
    }

    @Test
    fun queueDarkWithItems() {
        Prefs(org.robolectric.RuntimeEnvironment.getApplication()).darkTheme = true
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        val activity = launch()
        Engine.enqueue(
            listOf(
                "https://www.youtube.com/watch?v=demo000001",
                "https://open.spotify.com/track/demo000002"
            ),
            Engine.Mode.AUDIO
        )
        Engine.enqueue(listOf("https://www.youtube.com/watch?v=demo000003"), Engine.Mode.VIDEO)
        val items = Engine.snapshot()
        items.getOrNull(0)?.let {
            it.title = "Slow Rivers - Night Drive"
            it.status = Engine.Status.SAVED
            it.progress = 100
            it.detail = "Your file is saved."
        }
        items.getOrNull(1)?.let {
            it.title = "Paper Lanterns - Morning Light"
            it.status = Engine.Status.WORKING
            it.progress = 62
            it.detail = "Downloading · 62%"
        }
        items.getOrNull(2)?.let {
            it.title = "Harbour Line - Full Set (1080p)"
            it.status = Engine.Status.QUEUED
            it.detail = "Queued"
        }
        (activity as MainActivity).let {
            val method = MainActivity::class.java.getDeclaredMethod("refresh")
            method.isAccessible = true
            method.invoke(it)
        }
        capture(activity.window.decorView, "queue_dark_items")
    }

    @Test
    fun queueLightUpdateRow() {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
        val activity = launch()
        val row = activity.findViewById<View>(R.id.update_row)
        row.visibility = View.VISIBLE
        activity.findViewById<android.widget.TextView>(R.id.update_title).text = "Yank 0.2.0 is ready"
        activity.findViewById<android.widget.TextView>(R.id.update_note).text =
            "Tap install, then confirm once in Android's own prompt."
        capture(activity.window.decorView, "queue_light_update")
    }

    @Test
    fun settingsShowsAboutRow() {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
        val activity = launch()
        val inflated = activity.layoutInflater.inflate(R.layout.dialog_settings, null, false)
        capture(inflated, "settings_about_row")
    }

    @Test
    fun historyLight() {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
        val activity = launch()
        val prefs = Prefs(activity)
        prefs.clearHistory()
        prefs.addHistory(
            HistoryEntry(
                "Slow Rivers - Night Drive",
                "content://media/external/audio/media/1",
                "audio/mpeg",
                "9 Dec · 22:14",
                "8.4 MB",
                false
            )
        )
        prefs.addHistory(
            HistoryEntry(
                "Harbour Line - Full Set",
                "content://media/external/video/media/2",
                "video/mp4",
                "9 Dec · 21:02",
                "412 MB",
                true
            )
        )
        val method = MainActivity::class.java.getDeclaredMethod("refresh")
        method.isAccessible = true
        method.invoke(activity)
        activity.findViewById<View>(R.id.nav_history).performClick()
        capture(activity.window.decorView, "history_light")
    }

    @Test
    fun settingsSheet() {
        Prefs(org.robolectric.RuntimeEnvironment.getApplication()).darkTheme = true
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        val activity = launch()
        val method = MainActivity::class.java.getDeclaredMethod("buildSettingsDialog")
        method.isAccessible = true
        val dialog = method.invoke(activity) as android.app.Dialog
        dialog.show()
        capture(dialog.window!!.decorView, "settings_dark")
    }
}

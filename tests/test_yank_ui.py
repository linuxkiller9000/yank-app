from pathlib import Path
from subprocess import CompletedProcess
import sys

from PyQt6.QtWidgets import QApplication
from PyQt6.QtTest import QTest

import yanked_app
from yanked_app import ActivityRow, AudioSettingsDialog, DownloadWorker, YankApp, extract_urls


app = QApplication([])
window = YankApp()
window.show()
app.processEvents()

original_theme = window.current_theme
original_history = window.settings.value("history", "[]")

window.current_theme = "light"
window.apply_theme()
window.toggle_theme()
app.processEvents()
assert window.current_theme == "dark" and window.root.theme == "dark"
window.toggle_theme()
assert window.current_theme == "light" and window.root.theme == "light"
assert window.start_shortcut.key().toString() == "Ctrl+Return"

assert len(extract_urls("https://youtu.be/abc https://open.spotify.com/track/x")) == 2
spotify_url_from_ui = "https://open.spotify.com/track/3KR1JFRwYzha78aE9SpX3a?si=f81732d60b624afb"
assert extract_urls(spotify_url_from_ui) == [spotify_url_from_ui]
assert yanked_app.supported_platform("https://www.youtube.com/watch?v=one") == "YouTube"
assert yanked_app.supported_platform("https://open.spotify.com/track/x") == "Spotify"
assert yanked_app.supported_platform("https://example.com/audio") is None

# A button click emits clicked(bool); the handler must still read the pasted URL.
real_worker_class = yanked_app.DownloadWorker
class ClickCaptureWorker(real_worker_class):
    captured_links = []
    def __init__(self, links, *args, **kwargs):
        type(self).captured_links = list(links)
        super().__init__(links, *args, **kwargs)
    def run(self):
        self.completed.emit(True, "Test complete")

yanked_app.DownloadWorker = ClickCaptureWorker
try:
    window.urls.setPlainText(spotify_url_from_ui)
    window.folder.setText(str(Path.cwd()))
    window.start_button.click()
    assert ClickCaptureWorker.captured_links == [spotify_url_from_ui]
    window.worker.wait(1000)
    app.processEvents()
    QTest.qWait(90)
    app.processEvents()
finally:
    yanked_app.DownloadWorker = real_worker_class

removed = []
row = ActivityRow("https://youtu.be/abc", 4, removed.append)
row.set_title("A sample track")
row.remove_button.click()
assert removed == [4] and row.title_text == "A sample track"
row.set_state("complete", "Saved in Music")
assert row.state == "complete" and row.badge.text() == "Saved"
row.set_state("failed", "Network unavailable")
assert row.state == "failed" and row.badge.text() == "Issue"

light_colors = window.color_tokens(window.palette_for_theme("light"), "light")
dialog = AudioSettingsDialog(light_colors, str(Path.home() / "Music"), "mp3", "192", window)
dialog.format_combo.setCurrentIndex(dialog.format_combo.findData("opus"))
dialog.quality_combo.setCurrentIndex(dialog.quality_combo.findData("256"))
assert dialog.values()[1:] == ("opus", "256")
dialog.close()

streamed = []
result = DownloadWorker.run_command(
    [sys.executable, "-u", "-c", "print('__YANK_TITLE__Local demo', flush=True); print('[download] 24.0% of 1 MiB', flush=True)"],
    streamed.append,
)
assert result.returncode == 0 and any("__YANK_TITLE__" in line for line in streamed)
spotdl_title_worker = DownloadWorker([], "work/download-test/title")
spotdl_titles = []
spotdl_title_worker.item_title.connect(lambda index, title: spotdl_titles.append((index, title)))
spotdl_title_worker._observe_output(0, 'Downloaded "Artist - Track": https://example.com/audio', [False])
assert spotdl_titles == [(0, "Artist - Track")]

old_backend = yanked_app.backend_command
yanked_app.backend_command = lambda name: ["fake-tool"]
try:
    good = DownloadWorker(["https://youtube.com/watch?v=one"], "work/download-test/success", "opus", "256")
    def good_runner(command, on_output=None):
        if on_output:
            on_output("__YANK_TITLE__A local success track\n")
            on_output("[download] 50.0% of 1 MiB\n")
        return CompletedProcess(command, 0, "")
    good.run_command = good_runner
    good_result, good_titles, good_progress = [], [], []
    good.completed.connect(lambda ok, message: good_result.append((ok, message)))
    good.item_title.connect(lambda index, title: good_titles.append((index, title)))
    good.item_progress.connect(lambda index, percent, detail: good_progress.append((index, percent, detail)))
    good.run()
    assert good_result and good_result[0][0] is True
    assert good_titles == [(0, "A local success track")]
    assert good_progress and good_progress[0][1] == 50
    assert "--audio-format" in good._yt_dlp_command("https://youtube.com/watch?v=one")
    assert "--no-simulate" in good._yt_dlp_command("https://youtube.com/watch?v=one")
    assert "opus" in good._yt_dlp_command("https://youtube.com/watch?v=one")

    spotify = DownloadWorker(["https://open.spotify.com/track/demo"], "work/download-test/spotify", "flac", "320")
    spotify_commands = []
    spotify.run_command = lambda command, on_output=None: (spotify_commands.append(command) or CompletedProcess(command, 0, ""))
    spotify_result = []
    spotify.completed.connect(lambda ok, message: spotify_result.append((ok, message)))
    spotify.run()
    assert spotify_result and spotify_result[0][0]
    assert "--format" in spotify_commands[0] and "flac" in spotify_commands[0]
    assert "--bitrate" in spotify_commands[0] and "320k" in spotify_commands[0]

    bad = DownloadWorker(["https://youtube.com/watch?v=two"], "work/download-test/failure")
    bad.run_command = lambda command, on_output=None: CompletedProcess(command, 7, "ERROR: network unavailable")
    bad_result = []
    bad.item_finished.connect(lambda index, ok, detail: bad_result.append((index, ok, detail)))
    bad.completed.connect(lambda ok, message: bad_result.append(("complete", ok, message)))
    bad.run()
    assert bad_result[0][1] is False and "ERROR" in bad_result[0][2]
    assert bad_result[-1][1] is False and "1 failed" in bad_result[-1][2]

    unsupported = DownloadWorker(["https://example.com/audio"], "work/download-test/unsupported")
    unsupported.run_command = lambda *args, **kwargs: (_ for _ in ()).throw(AssertionError("unsupported host reached backend"))
    unsupported_result = []
    unsupported.item_finished.connect(lambda index, ok, detail: unsupported_result.append((ok, detail)))
    unsupported.run()
    assert unsupported_result and "Unsupported site" in unsupported_result[0][1]

    skipped = DownloadWorker(["https://youtube.com/watch?v=skip"], "work/download-test/skipped")
    skipped.skip_item(0)
    skipped.run_command = lambda *args, **kwargs: (_ for _ in ()).throw(AssertionError("removed item reached backend"))
    skipped_result = []
    skipped.completed.connect(lambda ok, message: skipped_result.append((ok, message)))
    skipped.run()
    assert skipped_result and skipped_result[0][0] and "removed from queue" in skipped_result[0][1]
finally:
    yanked_app.backend_command = old_backend

failed = ActivityRow("https://youtube.com/watch?v=bad")
failed.set_state("failed", "Network unavailable")
pending = []
window.rows = [failed]
window.start_download = lambda links_override: pending.extend(links_override)
window.retry_failed()
assert pending == [failed.url]
failed.retryable = False
pending.clear()
window.retry_failed()
assert not pending

removable = ActivityRow("https://youtube.com/watch?v=queued", 0, window.remove_queue_item, window.queue_surface)
window.rows = [removable]
window.worker = DownloadWorker([removable.url], "work/download-test/removed")
window.remove_queue_item(0)
assert removable.removed and removable.isHidden() and window.worker._was_skipped(0)
window.worker = None

window.rows = []
window.add_history_entry(row, True, "Saved successfully")
assert window.history_records[0]["title"] == "A sample track"

window.settings.setValue("theme", original_theme)
window.settings.setValue("history", original_history)
window.close()
app.quit()
print("PASS: themes, settings, history rendering, shortcut, queue actions, streaming titles/progress, and worker results")

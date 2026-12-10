"""Render the README screenshots from the real app, offscreen.

The queue is filled by a scripted stand-in for the download worker, so the
screenshots show real widgets with demo data. No network, no real downloads.

    QT_QPA_PLATFORM=offscreen PYTHONPATH=. python tools/render_screenshots.py docs
"""
import sys
import tempfile
import time
from pathlib import Path

from PyQt6.QtCore import QSettings
from PyQt6.QtWidgets import QApplication

import yanked_app
from yanked_app import AudioSettingsDialog, DownloadWorker, YankApp

out = Path(sys.argv[1] if len(sys.argv) > 1 else "docs")
out.mkdir(parents=True, exist_ok=True)
QSettings.setDefaultFormat(QSettings.Format.IniFormat)

DEMO = [
    ("https://www.youtube.com/watch?v=demo0000001", "Slow Rivers - Night Drive (demo)"),
    ("https://open.spotify.com/track/demo0000002", "Paper Lanterns - Morning Light (demo)"),
    ("https://www.youtube.com/watch?v=demo0000003", "Harbour Radio - Long Set (demo)"),
]


class ScriptedWorker(DownloadWorker):
    def run(self):
        self.item_started.emit(0, "Preparing your audio…")
        self.item_title.emit(0, DEMO[0][1])
        self.item_finished.emit(0, True, "Your audio is saved in the selected folder.")
        self.progress.emit(1, 3)
        self.item_started.emit(1, "Preparing your audio…")
        self.item_title.emit(1, DEMO[1][1])
        self.item_progress.emit(1, 62, "Downloading · 62%")
        for _ in range(200):
            time.sleep(0.05)


yanked_app.DownloadWorker = ScriptedWorker
app = QApplication([])
window = YankApp()
window.resize(1100, 720)
window.folder.setText("/home/you/Music")
window.show()


def settle(ms=400):
    end = time.time() + ms / 1000
    while time.time() < end:
        app.processEvents()
        time.sleep(0.01)


def shot(name):
    settle()
    window.grab().save(str(out / name))
    print("wrote", out / name)


for theme in ("dark", "light"):
    window.current_theme = theme
    window.apply_theme()
    window.show_section(0)
    window.urls.setPlainText("\n".join(url for url, _ in DEMO))
    shot(f"main-{theme}.png")

# Queue with a finished, a running and a waiting item (light theme, then dark).
window.start_download()
settle(1500)
shot("queue-light.png")
window.current_theme = "dark"
window.apply_theme()
shot("queue-dark.png")

window.history_records = [
    {"title": DEMO[0][1], "url": DEMO[0][0], "success": True, "detail": "Saved successfully", "folder": "/home/you/Music", "when": "Dec 01 · 07:12 PM"},
    {"title": DEMO[2][1], "url": DEMO[2][0], "success": False, "detail": "ERROR: network unavailable", "folder": "/home/you/Music", "when": "Dec 01 · 07:05 PM"},
]
window.render_history()
window.show_section(1)
window.activity_tabs.setCurrentIndex(1)
shot("history-dark.png")

dialog = AudioSettingsDialog(window.color_tokens(window.palette_for_theme("dark"), "dark"), "/home/you/Music", "mp3", "192", window)
dialog.show()
settle()
dialog.grab().save(str(out / "settings-dark.png"))
print("wrote", out / "settings-dark.png")
dialog.close()
sys.stdout.flush()
import os
os._exit(0)  # the scripted worker thread is still sleeping

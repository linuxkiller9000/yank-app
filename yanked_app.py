"""Yank MB3 — desktop audio downloader requiring PyQt6, yt-dlp, and (optionally) spotdl."""

from __future__ import annotations

import os
import json
import queue
import re
import shutil
import subprocess
import sys
import threading
import time
from datetime import datetime
from pathlib import Path
from urllib.parse import urlsplit

from PyQt6.QtCore import (
    QEasingCurve,
    QFileInfo,
    QPropertyAnimation,
    QSettings,
    QSize,
    Qt,
    QThread,
    QTimer,
    QUrl,
    pyqtSignal,
    pyqtProperty,
)
from PyQt6.QtGui import (
    QColor,
    QDesktopServices,
    QFont,
    QFontDatabase,
    QFontMetrics,
    QIcon,
    QKeySequence,
    QPainter,
    QPixmap,
    QPen,
    QPalette,
    QShortcut,
)
from PyQt6.QtWidgets import (
    QApplication,
    QComboBox,
    QDialog,
    QFileDialog,
    QFileIconProvider,
    QFrame,
    QGraphicsOpacityEffect,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QMainWindow,
    QProgressBar,
    QPushButton,
    QStyle,
    QStyleOptionButton,
    QStylePainter,
    QScrollArea,
    QTabWidget,
    QTextEdit,
    QVBoxLayout,
    QWidget,
)


APP_NAME = "yank"
BLUE = "#4169E1"
NERD_FONT = None
_NERD_FONT_CHECKED = False
ICONS = {
    "music": ("\uf001", "Y"),
    "folder": ("\uf07b", "▰"),
    "browse": ("\uf115", "▣"),
    "link": ("\uf0c1", "↗"),
    "activity": ("\uf080", "◌"),
    "download": ("\uf019", "↓"),
    "moon": ("\uf186", "◐"),
    "sun": ("\uf185", "☼"),
    "clock": ("\uf017", "◷"),
    "check": ("\uf00c", "✓"),
    "warning": ("\uf071", "!"),
    "spark": ("\uf0eb", "✦"),
    "retry": ("\uf021", "↻"),
    "history": ("\uf1da", "◴"),
    "remove": ("\uf00d", "×"),
    "settings": ("\uf013", "⚙"),
}


def icon(name: str) -> str:
    nerd, fallback = ICONS[name]
    return nerd if NERD_FONT else fallback


def resolve_app_icon() -> QIcon:
    """Load the project's icon for the window, taskbar, and in-app wordmark."""
    search_dirs = []
    if getattr(sys, "frozen", False):
        bundle_dir = getattr(sys, "_MEIPASS", None)
        if bundle_dir:
            search_dirs.append(Path(bundle_dir))
        search_dirs.append(Path(sys.executable).resolve().parent)
    search_dirs.append(Path(__file__).resolve().parent)

    seen = set()
    for directory in search_dirs:
        try:
            directory = directory.resolve()
        except OSError:
            continue
        if directory in seen:
            continue
        seen.add(directory)
        for candidate in (
            directory / "assets" / "icon-master.png",
            directory / "assets" / "icon.ico",
            directory / "icon-master.png",
            directory / "icon.ico",
        ):
            if candidate.is_file():
                app_icon = QIcon(str(candidate))
                if not app_icon.isNull():
                    return app_icon

    # PyInstaller embeds the ICO in the executable. Use that resource when the
    # source ICO isn't present beside a frozen build.
    if getattr(sys, "frozen", False):
        app_icon = QFileIconProvider().icon(QFileInfo(sys.executable))
        if not app_icon.isNull():
            return app_icon
    return QIcon()


def detect_nerd_font():
    """Qt font discovery must wait until QApplication has been constructed."""
    global NERD_FONT, _NERD_FONT_CHECKED
    if not _NERD_FONT_CHECKED:
        families = QFontDatabase.families()
        preferred = ("JetBrainsMono Nerd Font", "Symbols Nerd Font Mono", "Symbols Nerd Font")
        NERD_FONT = next(
            (family for preferred_name in preferred for family in families if family.lower() == preferred_name.lower()),
            next((family for family in families if "nerd font" in family.lower()), None),
        )
        _NERD_FONT_CHECKED = True


def set_icon_font(widget: QWidget, size: int = 11, weight=QFont.Weight.DemiBold):
    font = QFont(NERD_FONT or "Segoe UI Symbol", size, weight)
    widget.setFont(font)


def set_button_glyph(button: QPushButton, name: str, color: str, size: int = 11):
    """Render a Nerd Font glyph as a button icon while keeping its label in the system font."""
    font = QFont(NERD_FONT or "Segoe UI Symbol", size, QFont.Weight.DemiBold)
    glyph = icon(name)
    metrics = QFontMetrics(font)
    icon_width = max(20, metrics.horizontalAdvance(glyph) + 4)
    icon_height = max(20, metrics.height() + 2)
    pixmap = QPixmap(icon_width, icon_height)
    pixmap.fill(Qt.GlobalColor.transparent)
    painter = QPainter(pixmap)
    painter.setRenderHint(QPainter.RenderHint.TextAntialiasing)
    painter.setFont(font)
    painter.setPen(QColor(color))
    painter.drawText(pixmap.rect(), Qt.AlignmentFlag.AlignCenter, glyph)
    painter.end()
    button.setIcon(QIcon(pixmap))
    button.setIconSize(QSize(18, 18))
    button.setProperty("yankGlyphName", name)
    button.setProperty("yankGlyphSize", size)


def backend_command(name: str) -> list[str] | None:
    """Resolve a downloader from PATH, Python, or this frozen application."""
    module = {"yt-dlp": "yt_dlp", "spotdl": "spotdl"}[name]
    frozen = getattr(sys, "frozen", False)
    if frozen:
        # A PyInstaller build carries both Python backends inside this app. Start
        # the same executable in CLI mode so downloads work without a separate
        # Python installation on the user's computer.
        return [sys.executable, "--yank-backend", name]
    found = shutil.which(name)
    if found:
        return [found]
    python = sys.executable
    return [python, "-m", module] if python else None


def extract_urls(text: str) -> list[str]:
    """Extract HTTP(S) links from pasted text, one or many per line."""
    matches = re.findall(r"https?://[^\s<>\"']+", text, flags=re.IGNORECASE)
    return [link.rstrip(".,;)") for link in matches if link.rstrip(".,;)")]


def supported_platform(url: str) -> str | None:
    """Return the supported service for a link, or None for unsupported hosts."""
    host = urlsplit(url).netloc.lower().split(":", 1)[0].removeprefix("www.")
    if host == "youtu.be" or host.endswith(".youtube.com") or host == "youtube.com":
        return "YouTube"
    if host.endswith(".spotify.com") or host == "spotify.com":
        return "Spotify"
    return None


class AppCanvas(QWidget):
    """A quiet semantic-color canvas that keeps the content in focus."""

    def __init__(self, parent=None):
        super().__init__(parent)
        self.theme = "light"
        self.background = QColor("#F2F2F7")

    def set_theme(self, theme: str, background: str):
        self.theme = theme
        self.background = QColor(background)
        self.update()

    def paintEvent(self, event):
        painter = QPainter(self)
        painter.fillRect(self.rect(), self.background)


class MotionButton(QPushButton):
    """Standard button with a quick, interruptible press-scale response."""

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self._press_scale = 1.0
        self._scale_animation = QPropertyAnimation(self, b"pressScale", self)
        self._scale_animation.setDuration(115)
        self._scale_animation.setEasingCurve(QEasingCurve.Type.OutCubic)

    def get_press_scale(self) -> float:
        return self._press_scale

    def set_press_scale(self, value: float):
        self._press_scale = float(value)
        self.update()

    pressScale = pyqtProperty(float, get_press_scale, set_press_scale)

    def animate_scale(self, target: float):
        self._scale_animation.stop()
        self._scale_animation.setStartValue(self._press_scale)
        self._scale_animation.setEndValue(target)
        self._scale_animation.start()

    def mousePressEvent(self, event):
        if event.button() == Qt.MouseButton.LeftButton:
            self.animate_scale(0.97)
        super().mousePressEvent(event)

    def mouseReleaseEvent(self, event):
        super().mouseReleaseEvent(event)
        self.animate_scale(1.0)

    def keyPressEvent(self, event):
        if event.key() in (Qt.Key.Key_Space, Qt.Key.Key_Return, Qt.Key.Key_Enter):
            self.animate_scale(0.97)
        super().keyPressEvent(event)

    def keyReleaseEvent(self, event):
        super().keyReleaseEvent(event)
        self.animate_scale(1.0)

    def paintEvent(self, event):
        option = QStyleOptionButton()
        self.initStyleOption(option)
        painter = QStylePainter(self)
        center = self.rect().center()
        painter.translate(center)
        painter.scale(self._press_scale, self._press_scale)
        painter.translate(-center)
        painter.drawControl(QStyle.ControlElement.CE_PushButton, option)

class DownloadWorker(QThread):
    log = pyqtSignal(str)
    progress = pyqtSignal(int, int)
    item_started = pyqtSignal(int, str)
    item_title = pyqtSignal(int, str)
    item_detail = pyqtSignal(int, str)
    item_progress = pyqtSignal(int, int, str)
    item_finished = pyqtSignal(int, bool, str)
    completed = pyqtSignal(bool, str)

    def __init__(
        self,
        urls: list[str],
        folder: str,
        audio_format: str = "mp3",
        audio_quality: str = "192",
    ):
        super().__init__()
        self.urls = urls
        self.folder = folder
        self.audio_format = audio_format
        self.audio_quality = audio_quality
        self._skip_indices: set[int] = set()
        self._skip_lock = threading.Lock()
        self._last_progress: dict[int, int] = {}
        self._last_progress_time: dict[int, float] = {}

    @staticmethod
    def run_command(command: list[str], on_output=None) -> subprocess.CompletedProcess:
        """Stream backend output to the UI while retaining it for clear errors."""
        process = subprocess.Popen(
            command,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
            bufsize=1,
            creationflags=(subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0),
        )
        messages: queue.Queue = queue.Queue()
        sentinel = object()
        reader_done = threading.Event()

        def drain_output():
            try:
                if process.stdout is not None:
                    for line in process.stdout:
                        messages.put(line)
            finally:
                messages.put(sentinel)
                reader_done.set()

        threading.Thread(target=drain_output, daemon=True, name="yank-output-reader").start()
        collected: list[str] = []
        deadline = time.monotonic() + 60 * 60
        finished = False
        while not finished:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                process.terminate()
                try:
                    process.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()
                raise subprocess.TimeoutExpired(command, 60 * 60, output="".join(collected))
            try:
                entry = messages.get(timeout=min(0.15, remaining))
            except queue.Empty:
                if reader_done.is_set():
                    break
                continue
            if entry is sentinel:
                finished = True
                continue
            collected.append(entry)
            if on_output:
                on_output(entry)

        return subprocess.CompletedProcess(command, process.wait(), "".join(collected))

    def skip_item(self, index: int):
        with self._skip_lock:
            self._skip_indices.add(index)

    def _was_skipped(self, index: int) -> bool:
        with self._skip_lock:
            return index in self._skip_indices

    def _yt_dlp_command(self, url: str) -> list[str] | None:
        base = backend_command("yt-dlp")
        if base is None:
            return None
        quality = "0" if self.audio_quality == "best" else f"{self.audio_quality}K"
        return base + [
            "-x", "--no-simulate", "--audio-format", self.audio_format,
            "--audio-quality", quality,
            "-P", self.folder,
            "--print", "before_dl:__YANK_TITLE__%(title)s",
            url,
        ]

    def _observe_output(self, index: int, line: str, title_seen: list[bool]):
        clean = line.strip()
        marker = "__YANK_TITLE__"
        if marker in clean:
            title = clean.split(marker, 1)[1].strip()
            if title:
                title_seen[0] = True
                self.item_title.emit(index, title[:180])
        elif not title_seen[0]:
            named = re.search(r"\b(?:Downloading|Downloaded)\s+[\"“](.+?)[\"”](?=\s+(?:to|from)|:|$)", clean, re.IGNORECASE)
            if named:
                title_seen[0] = True
                self.item_title.emit(index, named.group(1)[:180])
            else:
                destination = re.search(r"(?:Destination|Writing video description to):\s*(.+)", clean, re.IGNORECASE)
                if destination:
                    name = Path(destination.group(1).strip().strip('"')).stem
                    if name and not title_seen[0]:
                        title_seen[0] = True
                        self.item_title.emit(index, name[:180])

        percent = re.search(r"(?:\[download\]\s*)?(\d+(?:\.\d+)?)\s*%", clean)
        if percent:
            amount = max(0, min(100, round(float(percent.group(1)))))
            previous = self._last_progress.get(index, -3)
            now = time.monotonic()
            last_time = self._last_progress_time.get(index, 0.0)
            if (amount >= previous + 2 and now - last_time >= 0.12) or amount == 100:
                self._last_progress[index] = amount
                self._last_progress_time[index] = now
                self.item_progress.emit(index, amount, f"Downloading · {amount}%")
        elif clean.startswith("[download]") and ("Destination:" in clean or "Downloading" in clean):
            self.item_detail.emit(index, "Preparing the audio file…")

    def run(self):
        successful = 0
        failed = 0
        skipped = 0
        total = len(self.urls)
        try:
            Path(self.folder).expanduser().mkdir(parents=True, exist_ok=True)
        except OSError as exc:
            self.completed.emit(False, f"Cannot create the save folder: {exc}")
            return

        for number, url in enumerate(self.urls, start=1):
            item_index = number - 1
            if self._was_skipped(item_index):
                skipped += 1
                self.progress.emit(number, total)
                continue
            if not re.match(r"^https?://", url, re.IGNORECASE):
                failed += 1
                self.item_finished.emit(item_index, False, "Only HTTP and HTTPS links are supported.")
                self.progress.emit(number, total)
                continue

            platform = supported_platform(url)
            if platform is None:
                failed += 1
                self.item_finished.emit(item_index, False, "Unsupported site. Use a YouTube or Spotify link.")
                self.progress.emit(number, total)
                continue

            self.item_started.emit(item_index, "Preparing your audio…")
            spotify = platform == "Spotify"
            command_base = backend_command("spotdl" if spotify else "yt-dlp")
            if command_base is None:
                failed += 1
                tool = "spotdl" if spotify else "yt-dlp"
                self.item_finished.emit(item_index, False, f"{tool} is missing. Install the app requirements.")
                self.progress.emit(number, total)
                continue

            if spotify:
                bitrate = "auto" if self.audio_quality == "best" else f"{self.audio_quality}k"
                command = command_base + [
                    "download", url, "--output", self.folder,
                    "--format", self.audio_format, "--bitrate", bitrate,
                ]
            else:
                command = self._yt_dlp_command(url)
                if command is None:
                    failed += 1
                    self.item_finished.emit(item_index, False, "yt-dlp is missing. Install the app requirements.")
                    self.progress.emit(number, total)
                    continue

            try:
                title_seen = [False]
                result = self.run_command(command, lambda line: self._observe_output(item_index, line, title_seen))
                if result.returncode != 0 and spotify:
                    self.item_started.emit(item_index, "Trying a YouTube fallback…")
                    fallback_command = self._yt_dlp_command(f"ytsearch:{url}")
                    if fallback_command is not None:
                        result = self.run_command(
                            fallback_command,
                            lambda line: self._observe_output(item_index, line, title_seen),
                        )
                if result.returncode == 0:
                    successful += 1
                    self.item_finished.emit(item_index, True, "Your audio is saved in the selected folder.")
                else:
                    failed += 1
                    detail = self._failure_detail(result.stdout, result.returncode)
                    self.item_finished.emit(item_index, False, detail)
            except FileNotFoundError as exc:
                failed += 1
                self.item_finished.emit(item_index, False, f"Could not start the downloader: {exc}")
            except subprocess.TimeoutExpired:
                failed += 1
                self.item_finished.emit(item_index, False, "This download timed out after one hour.")
            except Exception as exc:
                failed += 1
                self.item_finished.emit(item_index, False, f"Download error: {exc}")
            self.progress.emit(number, total)

        ok = failed == 0
        summary = f"Finished · {successful} downloaded"
        if failed:
            summary += f" · {failed} failed"
        if skipped:
            summary += f" · {skipped} removed from queue"
        self.completed.emit(ok, summary)

    @staticmethod
    def _failure_detail(output: str, returncode: int) -> str:
        """Select a concise, useful failure line from verbose backend output."""
        lines = [re.sub(r"\x1b\[[0-?]*[ -/]*[@-~]", "", line).strip() for line in output.splitlines()]
        useful = [line for line in lines if line and any(
            word in line.lower() for word in ("error", "unable", "unsupported", "failed", "not found")
        )]
        detail = useful[-1] if useful else f"The downloader exited with code {returncode}."
        return detail[:180]


class ActivityRow(QFrame):
    """A concise queue item with human-readable state instead of raw console text."""

    def __init__(self, url: str, index: int = 0, on_remove=None, parent=None):
        super().__init__(parent)
        self.setObjectName("activityRow")
        self.state = "queued"
        self.index = index
        self.removed = False
        self.history_saved = False
        self.retryable = True
        self.url = url
        host = urlsplit(url).netloc.lower().removeprefix("www.") or "Audio link"
        platform = supported_platform(url)
        host = platform or host
        host = host[:1].upper() + host[1:]
        self.title_text = host
        compact = url if len(url) <= 64 else f"{url[:61]}…"

        row = QHBoxLayout(self)
        row.setContentsMargins(11, 8, 11, 8)
        row.setSpacing(11)
        self.symbol = QLabel(icon("link"))
        self.symbol.setObjectName("iconBadge")
        self.symbol.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.symbol.setFixedSize(36, 36)
        set_icon_font(self.symbol, 12, QFont.Weight.DemiBold)
        row.addWidget(self.symbol)

        copy = QVBoxLayout()
        copy.setSpacing(2)
        self.title = QLabel(host)
        self.title.setObjectName("rowTitle")
        self.url_label = QLabel(compact)
        self.url_label.setObjectName("rowDetail")
        self.url_label.setToolTip(url)
        copy.addWidget(self.title)
        copy.addWidget(self.url_label)
        row.addLayout(copy, 1)

        self.badge = QLabel("Queued")
        self.badge.setObjectName("stateBadge")
        self.badge.setProperty("kind", "queued")
        self.badge.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.badge.setMinimumWidth(82)
        row.addWidget(self.badge)
        self.remove_button = MotionButton(icon("remove"))
        self.remove_button.setObjectName("removeButton")
        self.remove_button.setFixedSize(44, 44)
        self.remove_button.setAccessibleName("Remove link from queue")
        self.remove_button.setCursor(Qt.CursorShape.PointingHandCursor)
        self.remove_button.setToolTip("Remove this link from the queue")
        set_icon_font(self.remove_button, 10, QFont.Weight.DemiBold)
        if on_remove:
            self.remove_button.clicked.connect(lambda: on_remove(self.index))
        row.addWidget(self.remove_button)
        self.set_state("queued", "Waiting in queue")

    def set_title(self, title: str):
        title = " ".join(title.split()).strip()
        if title:
            self.title_text = title[:180]
            self.title.setText(self.title_text)
            self.title.setToolTip(title)

    def set_state(self, state: str, detail: str = ""):
        self.state = state
        copy = {"queued": "Queued", "downloading": "Working", "complete": "Saved", "failed": "Issue"}
        self.badge.setText(copy.get(state, "Queued"))
        self.badge.setProperty("kind", state)
        self.badge.style().unpolish(self.badge)
        self.badge.style().polish(self.badge)
        symbol = "link" if state == "queued" else "activity" if state == "downloading" else "check" if state == "complete" else "warning"
        self.symbol.setText(icon(symbol))
        self.url_label.setText(detail[:105] if detail else "Audio link")
        self.url_label.setToolTip(self.url)
        self.symbol.setProperty("kind", state)
        self.symbol.style().unpolish(self.symbol)
        self.symbol.style().polish(self.symbol)
        self.remove_button.setVisible(state == "queued" and not self.removed)


class HistoryRow(QFrame):
    def __init__(self, record: dict, open_folder, parent=None):
        super().__init__(parent)
        self.setObjectName("historyRow")
        row = QHBoxLayout(self)
        row.setContentsMargins(11, 8, 11, 8)
        row.setSpacing(10)
        success = bool(record.get("success"))
        symbol = QLabel(icon("check" if success else "warning"))
        symbol.setObjectName("historyIcon")
        symbol.setProperty("kind", "complete" if success else "failed")
        symbol.setAlignment(Qt.AlignmentFlag.AlignCenter)
        symbol.setFixedSize(34, 34)
        set_icon_font(symbol, 11, QFont.Weight.DemiBold)
        row.addWidget(symbol)

        labels = QVBoxLayout()
        labels.setSpacing(2)
        title = QLabel(record.get("title") or "Audio link")
        title.setObjectName("historyTitle")
        title.setToolTip(record.get("url", ""))
        result = "Saved" if success else "Failed · " + (record.get("detail") or "Download did not finish")
        subtitle = QLabel(f"{result}  ·  {record.get('when', 'Recently')}")
        subtitle.setObjectName("historySubtitle")
        subtitle.setToolTip(record.get("detail", ""))
        labels.addWidget(title)
        labels.addWidget(subtitle)
        row.addLayout(labels, 1)

        self.open_button = MotionButton("Open folder")
        self.open_button.setObjectName("openFolderButton")
        self.open_button.setCursor(Qt.CursorShape.PointingHandCursor)
        self.open_button.setMinimumHeight(44)
        self.open_button.setAccessibleName("Open downloaded file folder")
        set_button_glyph(self.open_button, "folder", self.palette().color(QPalette.ColorRole.Text).name(), 10)
        folder = record.get("folder", "")
        self.open_button.setToolTip(folder or "The save folder is not available")
        self.open_button.clicked.connect(lambda: open_folder(folder))
        row.addWidget(self.open_button)


class SettingsComboBox(QComboBox):
    """Paint a crisp theme-aware chevron where some native themes hide it."""

    def __init__(self, arrow_color: str, parent=None):
        super().__init__(parent)
        self.arrow_color = arrow_color

    def paintEvent(self, event):
        super().paintEvent(event)
        painter = QPainter(self)
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        painter.setPen(QPen(QColor(self.arrow_color), 1.6, Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap))
        center_y = self.height() / 2
        center_x = self.width() - 13
        painter.drawLine(round(center_x - 3), round(center_y - 1), round(center_x), round(center_y + 2))
        painter.drawLine(round(center_x), round(center_y + 2), round(center_x + 3), round(center_y - 1))


class AudioSettingsDialog(QDialog):
    def __init__(self, theme: dict, folder: str, audio_format: str, audio_quality: str, parent=None):
        super().__init__(parent)
        self.setWindowTitle("Yank settings")
        self.setMinimumWidth(440)
        self.setModal(True)
        layout = QVBoxLayout(self)
        layout.setContentsMargins(22, 20, 22, 20)
        layout.setSpacing(11)

        heading = QLabel("Audio preferences")
        heading.setObjectName("settingsTitle")
        detail = QLabel("Set the format, quality, and folder Yank uses by default.")
        detail.setObjectName("settingsDetail")
        detail.setWordWrap(True)
        layout.addWidget(heading)
        layout.addWidget(detail)

        folder_label = QLabel("Default save folder")
        folder_label.setObjectName("settingsLabel")
        layout.addWidget(folder_label)
        folder_row = QHBoxLayout()
        self.folder_input = QLineEdit(folder)
        self.folder_input.setObjectName("settingsInput")
        self.folder_input.setMinimumHeight(44)
        browse = MotionButton("Browse")
        browse.setObjectName("settingsBrowse")
        browse.setMinimumHeight(44)
        browse.setCursor(Qt.CursorShape.PointingHandCursor)
        set_button_glyph(browse, "browse", theme["text"], 10)
        browse.clicked.connect(self.browse_folder)
        folder_row.addWidget(self.folder_input, 1)
        folder_row.addWidget(browse)
        layout.addLayout(folder_row)

        format_label = QLabel("Audio format")
        format_label.setObjectName("settingsLabel")
        layout.addWidget(format_label)
        self.format_combo = SettingsComboBox(theme["muted"])
        self.format_combo.setObjectName("settingsCombo")
        for value, label in (("mp3", "MP3 · widely compatible"), ("m4a", "M4A · compact"), ("opus", "Opus · efficient"), ("flac", "FLAC · lossless"), ("wav", "WAV · uncompressed")):
            self.format_combo.addItem(label, value)
        format_index = self.format_combo.findData(audio_format)
        self.format_combo.setCurrentIndex(max(0, format_index))
        self.format_combo.setMinimumHeight(44)
        layout.addWidget(self.format_combo)

        quality_label = QLabel("Audio quality")
        quality_label.setObjectName("settingsLabel")
        layout.addWidget(quality_label)
        self.quality_combo = SettingsComboBox(theme["muted"])
        self.quality_combo.setObjectName("settingsCombo")
        for value, label in (("best", "Best available"), ("320", "320 kbps"), ("256", "256 kbps"), ("192", "192 kbps"), ("128", "128 kbps")):
            self.quality_combo.addItem(label, value)
        quality_index = self.quality_combo.findData(audio_quality)
        self.quality_combo.setCurrentIndex(max(0, quality_index))
        self.quality_combo.setMinimumHeight(44)
        layout.addWidget(self.quality_combo)

        buttons = QHBoxLayout()
        buttons.addStretch(1)
        cancel = MotionButton("Cancel")
        cancel.setObjectName("settingsCancel")
        cancel.setMinimumHeight(44)
        cancel.clicked.connect(self.reject)
        save = MotionButton("Save settings")
        save.setObjectName("settingsSave")
        save.setMinimumHeight(44)
        save.clicked.connect(self.accept)
        buttons.addWidget(cancel)
        buttons.addWidget(save)
        layout.addSpacing(3)
        layout.addLayout(buttons)

        c = theme
        self.setStyleSheet(f"""
            QDialog {{ background: {c['surface']}; color: {c['text']}; }}
            QLabel#settingsTitle {{ color: {c['text']}; font-size: 17.1pt; font-weight: 750; }}
            QLabel#settingsDetail {{ color: {c['muted']}; font-size: 9.9pt; }}
            QLabel#settingsLabel {{ color: {c['text']}; font-size: 9.9pt; font-weight: 700; margin-top: 3px; }}
            QLineEdit#settingsInput, QComboBox#settingsCombo {{ background: {c['field']}; color: {c['text']}; border: 1px solid {c['border']}; border-radius: 9px; padding: 0 10px; font-size: 9.9pt; }}
            QLineEdit#settingsInput:focus, QComboBox#settingsCombo:focus {{ border-color: {c['accent']}; }}
            QComboBox#settingsCombo::drop-down {{ subcontrol-origin: padding; subcontrol-position: right center; width: 24px; border-left: 1px solid {c['border']}; }}
            QComboBox#settingsCombo QAbstractItemView {{ background: {c['surface']}; color: {c['text']}; selection-background-color: {c['queued_bg']}; border: 1px solid {c['border']}; }}
            QPushButton#settingsBrowse, QPushButton#settingsCancel {{ background: {c['surface_alt']}; color: {c['text']}; border: 1px solid {c['border']}; border-radius: 9px; padding: 0 12px; font-size: 9pt; font-weight: 650; }}
            QPushButton#settingsSave {{ background: {c['accent']}; color: {c['accent_text']}; border: 0; border-radius: 9px; padding: 0 14px; font-size: 9pt; font-weight: 750; }}
        """)

    def browse_folder(self):
        selected = QFileDialog.getExistingDirectory(self, "Choose default save folder", self.folder_input.text())
        if selected:
            self.folder_input.setText(selected)

    def values(self):
        return (
            self.folder_input.text().strip(),
            self.format_combo.currentData(),
            self.quality_combo.currentData(),
        )


class YankApp(QMainWindow):
    THEMES = {
        "light": {
            QPalette.ColorRole.Window: "#F2F2F7",
            QPalette.ColorRole.Base: "#FFFFFF",
            QPalette.ColorRole.AlternateBase: "#F2F2F7",
            QPalette.ColorRole.WindowText: "#1C1C1E",
            QPalette.ColorRole.Text: "#1C1C1E",
            QPalette.ColorRole.Button: "#FFFFFF",
            QPalette.ColorRole.ButtonText: "#1C1C1E",
            QPalette.ColorRole.PlaceholderText: "#6C6C70",
            QPalette.ColorRole.Mid: "#D1D1D6",
            QPalette.ColorRole.Highlight: "#007AFF",
            QPalette.ColorRole.HighlightedText: "#FFFFFF",
            QPalette.ColorRole.Link: "#007AFF",
        },
        "dark": {
            QPalette.ColorRole.Window: "#1C1C1E",
            QPalette.ColorRole.Base: "#1C1C1E",
            QPalette.ColorRole.AlternateBase: "#2C2C2E",
            QPalette.ColorRole.WindowText: "#F2F2F7",
            QPalette.ColorRole.Text: "#F2F2F7",
            QPalette.ColorRole.Button: "#2C2C2E",
            QPalette.ColorRole.ButtonText: "#F2F2F7",
            QPalette.ColorRole.PlaceholderText: "#AEAEB2",
            QPalette.ColorRole.Mid: "#48484A",
            QPalette.ColorRole.Highlight: "#0A84FF",
            QPalette.ColorRole.HighlightedText: "#FFFFFF",
            QPalette.ColorRole.Link: "#0A84FF",
        },
    }

    @classmethod
    def palette_for_theme(cls, theme: str) -> QPalette:
        palette = QApplication.palette()
        for role, color in cls.THEMES[theme].items():
            palette.setColor(role, QColor(color))
        palette.setColor(QPalette.ColorRole.ToolTipBase, palette.color(QPalette.ColorRole.Base))
        palette.setColor(QPalette.ColorRole.ToolTipText, palette.color(QPalette.ColorRole.Text))
        return palette

    @staticmethod
    def color_tokens(palette: QPalette, theme: str) -> dict[str, str]:
        """Expose the active system palette through semantic design tokens."""
        value = lambda role: palette.color(role).name()
        success = QColor("#34C759" if theme == "dark" else "#248A3D")
        warning = QColor("#FF9F0A" if theme == "dark" else "#C93400")
        accent = palette.color(QPalette.ColorRole.Highlight)
        return {
            "canvas": value(QPalette.ColorRole.Window),
            "surface": value(QPalette.ColorRole.Base),
            "surface_alt": value(QPalette.ColorRole.AlternateBase),
            "field": value(QPalette.ColorRole.Base),
            "text": value(QPalette.ColorRole.Text),
            "muted": value(QPalette.ColorRole.PlaceholderText),
            "border": value(QPalette.ColorRole.Mid),
            "accent": value(QPalette.ColorRole.Highlight),
            "accent_text": value(QPalette.ColorRole.HighlightedText),
            "accent_hover": accent.lighter(112).name(),
            "track": value(QPalette.ColorRole.Mid),
            "success_bg": success.lighter(185).name() if theme == "light" else "#263B2B",
            "success": success.name(),
            "warning_bg": warning.lighter(175).name() if theme == "light" else "#45321F",
            "warning": warning.name(),
            "queued_bg": value(QPalette.ColorRole.AlternateBase),
        }

    def __init__(self):
        super().__init__()
        detect_nerd_font()
        self.worker: DownloadWorker | None = None
        self.rows: list[ActivityRow] = []
        self.settings = QSettings("yank", "yank")
        saved_theme = self.settings.value("theme", "light")
        self.current_theme = saved_theme if saved_theme in self.THEMES else "light"
        self.theme_palette = self.palette_for_theme(self.current_theme)
        self.theme_colors = self.color_tokens(self.theme_palette, self.current_theme)
        self.default_folder = str(self.settings.value("default_folder", str(Path.home() / "Music")))
        saved_format = str(self.settings.value("audio_format", "mp3"))
        saved_quality = str(self.settings.value("audio_quality", "192"))
        self.current_format = saved_format if saved_format in {"mp3", "m4a", "opus", "flac", "wav"} else "mp3"
        self.current_quality = saved_quality if saved_quality in {"best", "320", "256", "192", "128"} else "192"
        self.app_icon = resolve_app_icon()
        if not self.app_icon.isNull():
            self.setWindowIcon(self.app_icon)
            application = QApplication.instance()
            if application is not None:
                application.setWindowIcon(self.app_icon)
        try:
            self.history_records = json.loads(self.settings.value("history", "[]"))
            if not isinstance(self.history_records, list):
                self.history_records = []
        except (TypeError, ValueError):
            self.history_records = []
        self.history_records = [entry for entry in self.history_records if isinstance(entry, dict)][:30]
        self.download_folder = self.default_folder
        self.download_finished = True
        self.setWindowTitle(f"{APP_NAME} · Audio downloader")
        self.setMinimumSize(740, 700)
        self.resize(960, 700)
        self.build_ui()
        self.apply_theme()
        self.render_history()
        self.start_shortcut = QShortcut(QKeySequence("Ctrl+Return"), self)
        self.start_shortcut.setContext(Qt.ShortcutContext.WidgetWithChildrenShortcut)
        self.start_shortcut.activated.connect(self.start_download)

    def build_ui(self):
        self.root = AppCanvas(self)
        self.setCentralWidget(self.root)
        shell = QHBoxLayout(self.root)
        shell.setContentsMargins(0, 0, 0, 0)
        shell.setSpacing(0)

        self.sidebar = QFrame()
        self.sidebar.setObjectName("sidebar")
        self.sidebar.setMinimumWidth(218)
        self.sidebar.setMaximumWidth(218)
        self.sidebar_layout = QVBoxLayout(self.sidebar)
        self.sidebar_layout.setContentsMargins(14, 18, 14, 16)
        self.sidebar_layout.setSpacing(8)

        if self.app_icon.isNull():
            self.mark = QLabel(icon("music") if NERD_FONT else "Y")
            self.mark.setProperty("customIcon", False)
        else:
            self.mark = QLabel()
            self.mark.setPixmap(self.app_icon.pixmap(40, 40))
            self.mark.setProperty("customIcon", True)
        self.mark.setObjectName("brandMark")
        self.mark.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.mark.setFixedSize(44, 44)
        set_icon_font(self.mark, 18, QFont.Weight.Bold)
        brand_row = QHBoxLayout()
        brand_row.setSpacing(10)
        self.brand_copy = QWidget()
        self.brand_copy.setObjectName("brandCopy")
        brand_copy_layout = QVBoxLayout(self.brand_copy)
        brand_copy_layout.setContentsMargins(0, 0, 0, 0)
        brand_copy_layout.setSpacing(0)
        wordmark = QLabel("yank")
        wordmark.setObjectName("wordmark")
        eyebrow = QLabel("AUDIO")
        eyebrow.setObjectName("appEyebrow")
        brand_copy_layout.addWidget(wordmark)
        brand_copy_layout.addWidget(eyebrow)
        brand_row.addWidget(self.mark)
        brand_row.addWidget(self.brand_copy, 1)
        self.sidebar_layout.addLayout(brand_row)

        self.sidebar_section_label = QLabel("LIBRARY")
        self.sidebar_section_label.setObjectName("sidebarSectionLabel")
        self.sidebar_layout.addSpacing(20)
        self.sidebar_layout.addWidget(self.sidebar_section_label)
        self.nav_queue = MotionButton("Queue")
        self.nav_queue.setObjectName("navButton")
        self.nav_queue.setCheckable(True)
        self.nav_queue.setAccessibleName("Queue")
        self.nav_queue.setMinimumHeight(44)
        self.nav_history = MotionButton("History")
        self.nav_history.setObjectName("navButton")
        self.nav_history.setCheckable(True)
        self.nav_history.setAccessibleName("Download history")
        self.nav_history.setMinimumHeight(44)
        set_button_glyph(self.nav_queue, "activity", self.theme_colors["text"], 10)
        set_button_glyph(self.nav_history, "history", self.theme_colors["text"], 10)
        self.nav_queue.clicked.connect(lambda: self.show_section(0))
        self.nav_history.clicked.connect(lambda: self.show_section(1))
        self.sidebar_layout.addWidget(self.nav_queue)
        self.sidebar_layout.addWidget(self.nav_history)
        self.sidebar_layout.addStretch(1)

        self.settings_button = MotionButton("Settings")
        self.settings_button.setAccessibleName("Settings")
        self.settings_button.setObjectName("settingsButton")
        self.settings_button.setCursor(Qt.CursorShape.PointingHandCursor)
        self.settings_button.setMinimumHeight(44)
        self.settings_button.setToolTip("Audio format, quality, and default folder")
        self.settings_button.clicked.connect(self.open_settings)
        set_button_glyph(self.settings_button, "settings", self.theme_colors["text"], 10)
        self.settings_button.setToolTip("Audio format, quality, and default folder")
        self.sidebar_layout.addWidget(self.settings_button)
        self.theme_button = MotionButton()
        self.theme_button.setObjectName("themeButton")
        self.theme_button.setAccessibleName("Switch between light and dark appearance")
        self.theme_button.setMinimumHeight(44)
        self.theme_button.setToolTip("Switch between light and dark appearance")
        self.theme_button.clicked.connect(self.toggle_theme)
        set_button_glyph(self.theme_button, "moon", self.theme_colors["text"], 10)
        self.sidebar_layout.addWidget(self.theme_button)
        shell.addWidget(self.sidebar)

        self.main_panel = QWidget()
        self.main_panel.setObjectName("mainPanel")
        main_layout = QVBoxLayout(self.main_panel)
        main_layout.setContentsMargins(20, 14, 20, 16)
        main_layout.setSpacing(12)
        toolbar = QHBoxLayout()
        toolbar.setSpacing(12)
        self.sidebar_toggle = MotionButton("☰")
        self.sidebar_toggle.setObjectName("sidebarToggle")
        self.sidebar_toggle.setFixedSize(44, 44)
        self.sidebar_toggle.setAccessibleName("Collapse sidebar")
        self.sidebar_toggle.setToolTip("Collapse or expand sidebar")
        self.sidebar_toggle.clicked.connect(self.toggle_sidebar)
        toolbar.addWidget(self.sidebar_toggle)
        title_copy = QVBoxLayout()
        title_copy.setContentsMargins(0, 0, 0, 0)
        title_copy.setSpacing(1)
        self.section_title = QLabel("Queue")
        self.section_title.setObjectName("sectionTitle")
        self.section_detail = QLabel("Your downloads, ready at a glance.")
        self.section_detail.setObjectName("sectionDetail")
        title_copy.addWidget(self.section_title)
        title_copy.addWidget(self.section_detail)
        toolbar.addLayout(title_copy)
        toolbar.addStretch(1)
        main_layout.addLayout(toolbar)
        layout = QVBoxLayout()
        layout.setContentsMargins(0, 0, 0, 0)
        layout.setSpacing(10)
        main_layout.addLayout(layout, 1)
        shell.addWidget(self.main_panel, 1)

        self.form_card = QFrame()
        self.form_card.setObjectName("formCard")
        form = QVBoxLayout(self.form_card)
        form.setContentsMargins(16, 14, 16, 14)
        form.setSpacing(8)

        card_heading = QHBoxLayout()
        heading_copy = QVBoxLayout()
        heading_copy.setSpacing(1)
        heading = QLabel("Start with a link")
        heading.setObjectName("cardTitle")
        heading_subtitle = QLabel("Yank handles the rest.")
        heading_subtitle.setObjectName("cardSubtitle")
        heading_copy.addWidget(heading)
        heading_copy.addWidget(heading_subtitle)
        card_heading.addLayout(heading_copy)
        card_heading.addStretch(1)
        self.format_chip = QLabel()
        self.format_chip.setObjectName("formatChip")
        card_heading.addWidget(self.format_chip, 0, Qt.AlignmentFlag.AlignVCenter)
        self.update_format_chip()
        form.addLayout(card_heading)

        folder_label = self.field_label(icon("folder"), "Save to")
        form.addWidget(folder_label)
        folder_row = QHBoxLayout()
        folder_row.setSpacing(8)
        self.folder = QLineEdit(self.default_folder)
        self.folder.setObjectName("folderInput")
        self.folder.setMinimumHeight(44)
        self.folder.setClearButtonEnabled(True)
        browse = MotionButton("Browse")
        browse.setObjectName("browseButton")
        browse.setCursor(Qt.CursorShape.PointingHandCursor)
        browse.setMinimumHeight(44)
        set_button_glyph(browse, "browse", self.theme_colors["text"], 10)
        browse.clicked.connect(self.browse)
        folder_row.addWidget(self.folder, 1)
        folder_row.addWidget(browse)
        form.addLayout(folder_row)

        links_header = QHBoxLayout()
        links_header.setContentsMargins(0, 1, 0, 0)
        links_header.addWidget(self.field_label(icon("link"), "Your links"))
        links_header.addStretch(1)
        self.clear_button = MotionButton("Clear")
        self.clear_button.setObjectName("clearButton")
        self.clear_button.setCursor(Qt.CursorShape.PointingHandCursor)
        self.clear_button.setMinimumSize(44, 44)
        self.clear_button.setAccessibleName("Clear links")
        self.clear_button.clicked.connect(self.urls_clear)
        links_header.addWidget(self.clear_button)
        form.addLayout(links_header)

        hint = QLabel("One link per line, or paste several links at once.")
        hint.setObjectName("helperText")
        form.addWidget(hint)
        self.urls = QTextEdit()
        self.urls.setObjectName("linksInput")
        self.urls.setPlaceholderText("Paste Spotify or YouTube links here…")
        self.urls.setFixedHeight(78)
        self.urls.textChanged.connect(self.update_clear_enabled)
        self.update_clear_enabled()
        form.addWidget(self.urls)

        self.start_button = MotionButton("Start download")
        self.start_button.setObjectName("startButton")
        self.start_button.setMinimumHeight(48)
        self.start_button.setCursor(Qt.CursorShape.PointingHandCursor)
        self.start_button.setToolTip("Start downloading (Ctrl+Enter)")
        set_button_glyph(self.start_button, "download", self.theme_colors["accent_text"], 11)
        # QPushButton.clicked carries a checked-state boolean. Keep it out of
        # start_download's optional links_override argument, or the UI treats
        # a normal click as an empty queue.
        self.start_button.clicked.connect(lambda _checked=False: self.start_download())
        form.addWidget(self.start_button)
        layout.addWidget(self.form_card)

        self.activity_card = QFrame()
        self.activity_card.setObjectName("activityCard")
        activity_layout = QVBoxLayout(self.activity_card)
        activity_layout.setContentsMargins(15, 10, 15, 10)
        activity_layout.setSpacing(8)

        activity_header = QHBoxLayout()
        activity_icon = QLabel(icon("activity"))
        activity_icon.setObjectName("sectionIcon")
        set_icon_font(activity_icon, 12, QFont.Weight.DemiBold)
        activity_header.addWidget(activity_icon)
        activity_copy = QVBoxLayout()
        activity_copy.setSpacing(0)
        activity_title = QLabel("Activity")
        activity_title.setObjectName("activityTitle")
        activity_hint = QLabel("A clear view of what’s happening.")
        activity_hint.setObjectName("cardSubtitle")
        activity_copy.addWidget(activity_title)
        activity_copy.addWidget(activity_hint)
        activity_header.addLayout(activity_copy)
        activity_header.addStretch(1)
        self.retry_button = MotionButton("Retry failed")
        self.retry_button.setObjectName("retryButton")
        self.retry_button.setCursor(Qt.CursorShape.PointingHandCursor)
        self.retry_button.setToolTip("Retry every failed link in this queue")
        self.retry_button.setMinimumHeight(44)
        self.retry_button.setEnabled(False)
        set_button_glyph(self.retry_button, "retry", self.theme_colors["text"], 10)
        self.retry_button.clicked.connect(self.retry_failed)
        activity_header.addWidget(self.retry_button)
        self.queue_count = QLabel("0 ITEMS")
        self.queue_count.setObjectName("activityCount")
        activity_header.addWidget(self.queue_count)
        activity_layout.addLayout(activity_header)

        self.activity_tabs = QTabWidget()
        self.activity_tabs.setObjectName("activityTabs")
        self.activity_tabs.tabBar().hide()
        self.activity_tabs.currentChanged.connect(self.sync_navigation)
        queue_page = QWidget()
        queue_page.setObjectName("queuePage")
        queue_page_layout = QVBoxLayout(queue_page)
        queue_page_layout.setContentsMargins(0, 3, 0, 0)
        queue_page_layout.setSpacing(9)

        status_row = QHBoxLayout()
        status_caption = QLabel("DOWNLOAD PROGRESS")
        self.status_caption = status_caption
        status_caption.setObjectName("progressCaption")
        status_row.addWidget(status_caption)
        status_row.addStretch(1)
        self.status = QLabel("Ready when you are")
        self.status.setObjectName("globalStatus")
        self.status.setProperty("kind", "ready")
        status_row.addWidget(self.status)
        queue_page_layout.addLayout(status_row)

        self.progress_bar = QProgressBar()
        self.progress_bar.setObjectName("progressBar")
        self.progress_bar.setRange(0, 100)
        self.progress_bar.setValue(0)
        self.progress_bar.setTextVisible(False)
        self.progress_bar.setFixedHeight(6)
        queue_page_layout.addWidget(self.progress_bar)
        self.progress_animation = QPropertyAnimation(self.progress_bar, b"value", self)
        self.progress_animation.setDuration(240)
        self.progress_animation.setEasingCurve(QEasingCurve.Type.OutCubic)

        self.queue_scroll = QScrollArea()
        self.queue_scroll.setObjectName("queueScroll")
        self.queue_scroll.setWidgetResizable(True)
        self.queue_scroll.setFrameShape(QFrame.Shape.NoFrame)
        self.queue_scroll.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        self.queue_scroll.setMinimumHeight(60)
        self.queue_surface = QWidget()
        self.queue_surface.setObjectName("queueSurface")
        self.queue_layout = QVBoxLayout(self.queue_surface)
        self.queue_layout.setContentsMargins(1, 1, 5, 1)
        self.queue_layout.setSpacing(7)

        self.empty_state = QWidget()
        empty_layout = QVBoxLayout(self.empty_state)
        empty_layout.setContentsMargins(0, 10, 0, 10)
        empty_layout.setSpacing(5)
        empty_glyph = QLabel(icon("spark"))
        empty_glyph.setObjectName("emptyGlyph")
        empty_glyph.setAlignment(Qt.AlignmentFlag.AlignCenter)
        set_icon_font(empty_glyph, 21, QFont.Weight.DemiBold)
        self.empty_title = QLabel("Your queue is quiet.")
        self.empty_title.setObjectName("emptyTitle")
        self.empty_title.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.empty_detail = QLabel("Add a link above and your downloads will show up here.")
        self.empty_detail.setObjectName("emptyDetail")
        self.empty_detail.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.empty_detail.setWordWrap(True)
        empty_layout.addWidget(empty_glyph)
        empty_layout.addWidget(self.empty_title)
        empty_layout.addWidget(self.empty_detail)
        self.queue_layout.addWidget(self.empty_state)
        self.queue_layout.addStretch(1)
        self.queue_scroll.setWidget(self.queue_surface)
        queue_page_layout.addWidget(self.queue_scroll, 1)
        self.activity_tabs.addTab(queue_page, "Queue")

        history_page = QWidget()
        history_page.setObjectName("historyPage")
        history_page_layout = QVBoxLayout(history_page)
        history_page_layout.setContentsMargins(0, 3, 0, 0)
        history_page_layout.setSpacing(8)
        history_header = QHBoxLayout()
        history_heading = QLabel("Recent downloads")
        history_heading.setObjectName("historyHeading")
        history_header.addWidget(history_heading)
        history_header.addStretch(1)
        self.clear_history_button = MotionButton("Clear history")
        self.clear_history_button.setObjectName("clearButton")
        self.clear_history_button.setMinimumHeight(44)
        self.clear_history_button.setCursor(Qt.CursorShape.PointingHandCursor)
        self.clear_history_button.clicked.connect(self.clear_history)
        history_header.addWidget(self.clear_history_button)
        history_page_layout.addLayout(history_header)

        self.history_scroll = QScrollArea()
        self.history_scroll.setObjectName("historyScroll")
        self.history_scroll.setWidgetResizable(True)
        self.history_scroll.setFrameShape(QFrame.Shape.NoFrame)
        self.history_scroll.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        self.history_scroll.setMinimumHeight(60)
        self.history_surface = QWidget()
        self.history_surface.setObjectName("historySurface")
        self.history_layout = QVBoxLayout(self.history_surface)
        self.history_layout.setContentsMargins(1, 1, 5, 1)
        self.history_layout.setSpacing(7)
        self.history_empty = QLabel("Your recent downloads will appear here.")
        self.history_empty.setObjectName("historyEmpty")
        self.history_empty.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.history_empty.setWordWrap(True)
        self.history_layout.addWidget(self.history_empty)
        self.history_layout.addStretch(1)
        self.history_scroll.setWidget(self.history_surface)
        history_page_layout.addWidget(self.history_scroll, 1)
        self.activity_tabs.addTab(history_page, "History")
        activity_layout.addWidget(self.activity_tabs, 1)
        layout.addWidget(self.activity_card, 1)

        self.spinner_timer = QTimer(self)
        self.spinner_timer.setInterval(460)
        self.spinner_timer.timeout.connect(self.pulse_active_rows)
        self._sidebar_collapsed = False
        self._sidebar_animation = QPropertyAnimation(self.sidebar, b"maximumWidth", self)
        self._sidebar_animation.setDuration(190)
        self._sidebar_animation.setEasingCurve(QEasingCurve.Type.OutCubic)
        self._sidebar_animation.finished.connect(self.finish_sidebar_animation)
        self._sidebar_user_override = False
        self.show_section(0)
        saved_collapsed = self.settings.value("sidebar_collapsed", False, type=bool)
        if self.settings.contains("sidebar_collapsed"):
            self.set_sidebar_collapsed(saved_collapsed, persist=False, animate=False)
        elif self.width() < 850:
            self.set_sidebar_collapsed(True, persist=False, animate=False)

    @staticmethod
    def field_label(symbol: str, text: str):
        label = QWidget()
        row = QHBoxLayout(label)
        row.setContentsMargins(0, 0, 0, 0)
        row.setSpacing(7)
        glyph = QLabel(symbol)
        glyph.setObjectName("fieldIcon")
        set_icon_font(glyph, 10, QFont.Weight.DemiBold)
        title = QLabel(text)
        title.setObjectName("fieldLabel")
        row.addWidget(glyph)
        row.addWidget(title)
        row.addStretch(1)
        return label

    def update_format_chip(self):
        quality = "BEST" if self.current_quality == "best" else f"{self.current_quality} KBPS"
        self.format_chip.setText(f"{self.current_format.upper()}  ·  {quality}")

    def apply_theme(self):
        self.theme_palette = self.palette_for_theme(self.current_theme)
        self.theme_colors = self.color_tokens(self.theme_palette, self.current_theme)
        c = self.theme_colors
        QApplication.instance().setPalette(self.theme_palette)
        self.setPalette(self.theme_palette)
        self.root.set_theme(self.current_theme, c["canvas"])
        mode_name = "Dark appearance" if self.current_theme == "light" else "Light appearance"
        self.theme_button.setText("" if self._sidebar_collapsed else mode_name)
        set_button_glyph(
            self.theme_button,
            "moon" if self.current_theme == "light" else "sun",
            c["text"],
            10,
        )
        self.theme_button.setAccessibleName(f"Switch to {mode_name.lower()}")
        self.setStyleSheet(f"""
            QFrame#sidebar {{ background: {c['surface_alt']}; border-right: 1px solid {c['border']}; }}
            QWidget#mainPanel {{ background: {c['canvas']}; }}
            QFrame#formCard, QFrame#activityCard {{
                background: {c['surface']}; border: 1px solid {c['border']}; border-radius: 14px;
            }}
            QLabel#brandMark {{ background: {c['accent']}; color: {c['surface']}; border: 0; border-radius: 10px; }}
            QLabel#brandMark[customIcon="true"] {{ background: transparent; border: 0; border-radius: 0; }}
            QLabel#wordmark {{ color: {c['text']}; font-size: 18pt; font-weight: 750; letter-spacing: .1px; }}
            QLabel#appEyebrow, QLabel#sidebarSectionLabel {{ color: {c['muted']}; font-size: 8.5pt; font-weight: 650; letter-spacing: .7px; }}
            QLabel#sectionTitle {{ color: {c['text']}; font-size: 19pt; font-weight: 700; }}
            QLabel#sectionDetail {{ color: {c['muted']}; font-size: 10pt; }}
            QLabel#cardSubtitle {{ color: {c['muted']}; font-size: 10pt; }}
            QLabel#cardTitle, QLabel#activityTitle {{ color: {c['text']}; font-size: 13.5pt; font-weight: 700; }}
            QLabel#fieldLabel {{ color: {c['text']}; font-size: 10pt; font-weight: 650; }}
            QLabel#fieldIcon {{ color: {c['accent']}; }}
            QLabel#helperText {{ color: {c['muted']}; font-size: 9pt; }}
            QLabel#formatChip {{ color: {c['accent']}; background: {c['queued_bg']}; border-radius: 7px; padding: 5px 8px; font-size: 8.5pt; font-weight: 700; }}
            QLabel#sectionIcon, QLabel#emptyGlyph {{ color: {c['accent']}; }}
            QLabel#activityCount {{ color: {c['muted']}; background: {c['queued_bg']}; border-radius: 7px; padding: 6px 9px; font-size: 8.5pt; font-weight: 700; }}
            QLabel#globalStatus {{ color: {c['muted']}; font-size: 9.5pt; font-weight: 600; }}
            QLabel#globalStatus[kind="busy"] {{ color: {c['accent']}; }}
            QLabel#globalStatus[kind="success"] {{ color: {c['success']}; }}
            QLabel#globalStatus[kind="error"] {{ color: {c['warning']}; }}
            QLabel#emptyTitle {{ color: {c['text']}; font-size: 12pt; font-weight: 650; }}
            QLabel#emptyDetail {{ color: {c['muted']}; font-size: 9pt; }}
            QLineEdit#folderInput, QTextEdit#linksInput {{
                background: {c['field']}; color: {c['text']}; border: 1px solid {c['border']};
                border-radius: 9px; padding: 8px 11px; font-size: 10pt; selection-background-color: {c['accent']};
            }}
            QLineEdit#folderInput:focus, QTextEdit#linksInput:focus {{ border: 2px solid {c['accent']}; }}
            QTextEdit#linksInput {{ padding: 9px 10px; }}
            QPushButton#themeButton, QPushButton#settingsButton, QPushButton#browseButton,
            QPushButton#retryButton, QPushButton#openFolderButton {{
                background: {c['surface_alt']}; color: {c['text']}; border: 1px solid {c['border']};
                border-radius: 9px; padding: 0 12px; font-size: 10pt; font-weight: 600; min-height: 44px;
            }}
            QPushButton#themeButton:hover, QPushButton#settingsButton:hover, QPushButton#browseButton:hover,
            QPushButton#retryButton:hover, QPushButton#openFolderButton:hover {{ border-color: {c['accent']}; background: {c['queued_bg']}; }}
            QPushButton#themeButton:pressed, QPushButton#settingsButton:pressed, QPushButton#browseButton:pressed,
            QPushButton#retryButton:pressed, QPushButton#openFolderButton:pressed {{ background: {c['track']}; }}
            QPushButton#retryButton:disabled {{ color: {c['muted']}; background: {c['surface_alt']}; border-color: {c['border']}; }}
            QPushButton#navButton {{ text-align: left; background: transparent; color: {c['text']}; border: 0; border-radius: 9px; padding: 0 12px; font-size: 10pt; font-weight: 550; min-height: 44px; }}
            QPushButton#navButton:hover {{ background: {c['queued_bg']}; }}
            QPushButton#navButton:checked {{ background: {c['accent']}; color: {c['accent_text']}; font-weight: 650; }}
            QPushButton#sidebarToggle {{ background: transparent; color: {c['text']}; border: 1px solid {c['border']}; border-radius: 9px; font-size: 13pt; }}
            QPushButton#sidebarToggle:hover {{ background: {c['surface_alt']}; border-color: {c['accent']}; }}
            QPushButton#clearButton {{ background: transparent; border: 0; color: {c['muted']}; padding: 0 8px; font-size: 9.5pt; font-weight: 600; min-height: 44px; }}
            QPushButton#clearButton:hover {{ color: {c['accent']}; }}
            QPushButton#clearButton:disabled {{ color: {c['muted']}; }}
            QPushButton#removeButton {{ background: transparent; color: {c['muted']}; border: 0; border-radius: 8px; font-size: 12pt; font-weight: 600; min-width: 44px; min-height: 44px; }}
            QPushButton#removeButton:hover {{ background: {c['warning_bg']}; color: {c['warning']}; }}
            QPushButton#startButton {{ background: {c['accent']}; color: {c['accent_text']}; border: 0; border-radius: 10px; padding: 0 15px; font-size: 11pt; font-weight: 700; }}
            QPushButton#startButton:hover {{ background: {c['accent_hover']}; }}
            QPushButton#startButton:pressed {{ background: {c['accent_hover']}; }}
            QPushButton#startButton:disabled {{ background: {c['track']}; color: {c['muted']}; }}
            QProgressBar#progressBar {{ background: {c['track']}; border: 0; border-radius: 3px; }}
            QProgressBar#progressBar::chunk {{ background: {c['accent']}; border-radius: 3px; }}
            QTabWidget#activityTabs::pane {{ background: transparent; border: 0; }}
            QTabBar::tab {{ background: transparent; color: {c['muted']}; border: 0; border-bottom: 2px solid transparent; padding: 7px 12px; margin-right: 4px; font-size: 9pt; font-weight: 650; }}
            QTabBar::tab:hover {{ color: {c['text']}; }}
            QTabBar::tab:selected {{ color: {c['accent']}; border-bottom-color: {c['accent']}; }}
            QScrollArea#queueScroll, QWidget#queueSurface {{ background: transparent; border: 0; }}
            QScrollArea#historyScroll, QWidget#historySurface {{ background: transparent; border: 0; }}
            QFrame#activityRow {{ background: {c['surface']}; border: 1px solid {c['border']}; border-radius: 10px; }}
            QLabel#iconBadge {{ color: {c['accent']}; background: {c['queued_bg']}; border-radius: 11px; }}
            QLabel#iconBadge[kind="complete"] {{ color: {c['success']}; background: {c['success_bg']}; }}
            QLabel#iconBadge[kind="failed"] {{ color: {c['warning']}; background: {c['warning_bg']}; }}
            QLabel#rowTitle {{ color: {c['text']}; font-size: 9pt; font-weight: 700; }}
            QLabel#rowDetail {{ color: {c['muted']}; font-size: 8.5pt; }}
            QLabel#stateBadge {{ color: {c['muted']}; background: {c['queued_bg']}; border-radius: 8px; padding: 5px 8px; font-size: 8.5pt; font-weight: 750; }}
            QLabel#stateBadge[kind="downloading"] {{ color: {c['accent']}; background: {c['queued_bg']}; }}
            QLabel#stateBadge[kind="complete"] {{ color: {c['success']}; background: {c['success_bg']}; }}
            QLabel#stateBadge[kind="failed"] {{ color: {c['warning']}; background: {c['warning_bg']}; }}
            QLabel#historyHeading {{ color: {c['text']}; font-size: 9.9pt; font-weight: 700; }}
            QLabel#historyEmpty {{ color: {c['muted']}; font-size: 9pt; padding: 24px 10px; }}
            QFrame#historyRow {{ background: {c['surface_alt']}; border: 1px solid {c['border']}; border-radius: 12px; }}
            QLabel#historyIcon {{ color: {c['success']}; background: {c['success_bg']}; border-radius: 10px; }}
            QLabel#historyIcon[kind="failed"] {{ color: {c['warning']}; background: {c['warning_bg']}; }}
            QLabel#historyTitle {{ color: {c['text']}; font-size: 9pt; font-weight: 700; }}
            QLabel#historySubtitle {{ color: {c['muted']}; font-size: 8.5pt; }}
            QScrollBar:vertical {{ background: transparent; width: 6px; margin: 2px 0; }}
            QScrollBar::handle:vertical {{ background: {c['border']}; border-radius: 3px; min-height: 24px; }}
            QScrollBar::handle:vertical:hover {{ background: {c['muted']}; }}
            QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical {{ height: 0; }}
            QScrollBar::add-page:vertical, QScrollBar::sub-page:vertical {{ background: transparent; }}
        """)
        self.refresh_button_glyphs()
        self.settings.setValue("theme", self.current_theme)

    def toggle_theme(self):
        self.current_theme = "dark" if self.current_theme == "light" else "light"
        self.apply_theme()

    def show_section(self, index: int):
        if hasattr(self, "activity_tabs"):
            self.activity_tabs.setCurrentIndex(index)
            self.sync_navigation(index)

    def sync_navigation(self, index: int):
        if not hasattr(self, "nav_queue"):
            return
        is_history = index == 1
        self.nav_queue.setChecked(not is_history)
        self.nav_history.setChecked(is_history)
        self.section_title.setText("History" if is_history else "Queue")
        self.section_detail.setText(
            "Your recent downloads and saved files." if is_history
            else "Your downloads, ready at a glance."
        )
        self.form_card.setVisible(not is_history)
        self.retry_button.setVisible(not is_history)
        self.queue_count.setVisible(not is_history)
        self.status_caption.setVisible(not is_history)
        self.status.setVisible(not is_history)
        self.progress_bar.setVisible(not is_history)
        self.refresh_button_glyphs()

    def set_sidebar_collapsed(self, collapsed: bool, persist: bool = True, animate: bool = True):
        self._sidebar_collapsed = bool(collapsed)
        target_width = 72 if collapsed else 218
        if animate and hasattr(self, "_sidebar_animation"):
            current_width = self.sidebar.width()
            self._sidebar_animation.stop()
            self.sidebar.setMinimumWidth(min(current_width, target_width))
            self.sidebar.setMaximumWidth(max(current_width, target_width))
            self._sidebar_target_width = target_width
            self._sidebar_animation.setStartValue(current_width)
            self._sidebar_animation.setEndValue(target_width)
            self._sidebar_animation.start()
        else:
            self.sidebar.setMinimumWidth(target_width)
            self.sidebar.setMaximumWidth(target_width)
        self.brand_copy.setVisible(not collapsed)
        self.sidebar_section_label.setVisible(not collapsed)
        self.nav_queue.setText("" if collapsed else "Queue")
        self.nav_history.setText("" if collapsed else "History")
        self.settings_button.setText("" if collapsed else "Settings")
        mode_name = "Dark appearance" if self.current_theme == "light" else "Light appearance"
        self.theme_button.setText("" if collapsed else mode_name)
        self.theme_button.setAccessibleName(f"Switch to {mode_name.lower()}")
        self.sidebar_toggle.setAccessibleName("Expand sidebar" if collapsed else "Collapse sidebar")
        for button in (self.nav_queue, self.nav_history, self.settings_button, self.theme_button):
            if collapsed:
                button.setFixedWidth(44)
            else:
                button.setMinimumWidth(0)
                button.setMaximumWidth(16777215)
        self.refresh_button_glyphs()
        if persist:
            self.settings.setValue("sidebar_collapsed", bool(collapsed))

    def refresh_button_glyphs(self):
        if not hasattr(self, "theme_colors"):
            return
        c = self.theme_colors
        for button in self.findChildren(QPushButton):
            name = button.property("yankGlyphName")
            if not name:
                continue
            color = c["text"]
            if button.objectName() == "navButton" and button.isChecked():
                color = c["accent_text"]
            elif button.objectName() == "startButton":
                color = c["accent_text"] if button.isEnabled() else c["muted"]
            elif button.objectName() == "retryButton" and not button.isEnabled():
                color = c["muted"]
            set_button_glyph(button, str(name), color, int(button.property("yankGlyphSize") or 11))

    def finish_sidebar_animation(self):
        width = getattr(self, "_sidebar_target_width", self.sidebar.width())
        self.sidebar.setMinimumWidth(width)
        self.sidebar.setMaximumWidth(width)

    def toggle_sidebar(self):
        self._sidebar_user_override = True
        self.set_sidebar_collapsed(not self._sidebar_collapsed)

    def resizeEvent(self, event):
        super().resizeEvent(event)
        if hasattr(self, "sidebar") and not self._sidebar_user_override:
            compact = self.width() < 850
            if compact != self._sidebar_collapsed:
                self.set_sidebar_collapsed(compact, persist=False)

    def urls_clear(self):
        self.urls.clear()

    def update_clear_enabled(self):
        self.clear_button.setEnabled(bool(self.urls.toPlainText().strip()))

    def browse(self):
        selected = QFileDialog.getExistingDirectory(self, "Choose save location", self.folder.text())
        if selected:
            self.folder.setText(selected)

    def open_settings(self):
        dialog = AudioSettingsDialog(
            self.theme_colors, self.folder.text(),
            self.current_format, self.current_quality, self,
        )
        if dialog.exec() != QDialog.DialogCode.Accepted:
            return
        folder, audio_format, audio_quality = dialog.values()
        if not folder:
            self.set_status("Choose a default save folder in Settings", "error")
            return
        self.default_folder = folder
        self.current_format = audio_format
        self.current_quality = audio_quality
        self.folder.setText(folder)
        self.settings.setValue("default_folder", folder)
        self.settings.setValue("audio_format", audio_format)
        self.settings.setValue("audio_quality", audio_quality)
        self.update_format_chip()
        self.set_status("Settings saved", "success")

    def set_status(self, text: str, kind: str = "ready"):
        self.status.setText(text)
        self.status.setProperty("kind", kind)
        self.status.style().unpolish(self.status)
        self.status.style().polish(self.status)

    def set_queue_count(self, count: int):
        self.queue_count.setText(f"{count} ITEM" if count == 1 else f"{count} ITEMS")
        self.activity_tabs.setTabText(1, f"History · {len(self.history_records)}")

    def clear_queue(self):
        while self.queue_layout.count():
            item = self.queue_layout.takeAt(0)
            widget = item.widget()
            if widget is self.empty_state:
                continue
            if widget:
                widget.deleteLater()
        self.rows.clear()
        self.queue_layout.addWidget(self.empty_state)
        self.queue_layout.addStretch(1)
        self.empty_state.show()

    def show_empty_state(self, title: str, detail: str):
        self.empty_title.setText(title)
        self.empty_detail.setText(detail)
        self.empty_state.show()

    def start_download(self, links_override: list[str] | None = None):
        if self.worker is not None and self.worker.isRunning():
            return
        links = links_override if links_override is not None else extract_urls(self.urls.toPlainText())
        directory = self.folder.text().strip()
        if not links:
            self.activity_tabs.setCurrentIndex(0)
            self.set_status("Add a valid link to begin", "error")
            self.show_empty_state("No links yet.", "Paste one or more Spotify or YouTube links above.")
            return
        if not directory:
            self.activity_tabs.setCurrentIndex(0)
            self.set_status("Choose where to save your audio", "error")
            return

        self.clear_queue()
        self.empty_state.hide()
        self.activity_tabs.setCurrentIndex(0)
        self.set_queue_count(len(links))
        self.retry_button.setEnabled(False)
        self.progress_animation.stop()
        self.progress_bar.setValue(0)
        self.download_folder = directory
        for index, url in enumerate(links):
            row = ActivityRow(url, index, self.remove_queue_item, self.queue_surface)
            if index < 12:
                opacity = QGraphicsOpacityEffect(row)
                row.setGraphicsEffect(opacity)
                fade = QPropertyAnimation(opacity, b"opacity", row)
                fade.setDuration(190)
                fade.setStartValue(0.35)
                fade.setEndValue(1.0)
                fade.setEasingCurve(QEasingCurve.Type.OutCubic)
                row._fade_animation = fade
            self.queue_layout.insertWidget(self.queue_layout.count() - 1, row)
            self.rows.append(row)
            if index < 12:
                fade.start()

        self.start_button.setEnabled(False)
        self.download_finished = False
        self.start_button.setText("Downloading…")
        set_button_glyph(self.start_button, "activity", self.theme_colors["muted"], 11)
        self.set_status(f"Preparing {len(links)} download{'s' if len(links) != 1 else ''}…", "busy")
        self.worker = DownloadWorker(links, directory, self.current_format, self.current_quality)
        self.worker.item_started.connect(self.on_item_started)
        self.worker.item_title.connect(self.on_item_title)
        self.worker.item_detail.connect(self.on_item_detail)
        self.worker.item_progress.connect(self.on_item_progress)
        self.worker.item_finished.connect(self.on_item_finished)
        self.worker.progress.connect(self.update_progress)
        self.worker.completed.connect(self.finish_download)
        self.worker.finished.connect(self.on_worker_thread_finished)
        self.worker.start()

    def remove_queue_item(self, index: int):
        if not 0 <= index < len(self.rows):
            return
        row = self.rows[index]
        if row.state != "queued" or row.removed:
            return
        row.removed = True
        row.hide()
        if self.worker is not None:
            self.worker.skip_item(index)
        self.set_queue_count(sum(not item.removed for item in self.rows))
        self.set_status("Link removed from the queue", "ready")

    def retry_failed(self):
        failed_links = [row.url for row in self.rows if row.state == "failed" and row.retryable and not row.removed]
        if failed_links:
            self.start_download(failed_links)

    def on_item_started(self, index: int, detail: str):
        if 0 <= index < len(self.rows):
            if self.rows[index].removed:
                return
            self.rows[index].set_state("downloading", detail)
            self.set_status(detail, "busy")
        if not self.spinner_timer.isActive():
            self.spinner_timer.start()

    def on_item_title(self, index: int, title: str):
        if 0 <= index < len(self.rows) and not self.rows[index].removed:
            row = self.rows[index]
            row.set_title(title)
            self.set_status(f"Downloading · {row.title_text}", "busy")

    def on_item_detail(self, index: int, detail: str):
        if 0 <= index < len(self.rows) and not self.rows[index].removed:
            row = self.rows[index]
            row.set_state("downloading", detail)

    def on_item_progress(self, index: int, percent: int, detail: str):
        if 0 <= index < len(self.rows) and not self.rows[index].removed:
            row = self.rows[index]
            row.set_state("downloading", detail)
            total = max(len(self.rows), 1)
            self.animate_progress(round(((index + percent / 100) / total) * 100))
            self.set_status(f"{row.title_text} · {percent}%", "busy")

    def on_item_finished(self, index: int, success: bool, detail: str):
        if 0 <= index < len(self.rows):
            row = self.rows[index]
            if row.removed:
                return
            row.set_state("complete" if success else "failed", detail)
            if not success and ("Unsupported site" in detail or "Only HTTP and HTTPS" in detail):
                row.retryable = False
            self.add_history_entry(row, success, detail)
        if not any(row.state == "downloading" and not row.removed for row in self.rows):
            self.spinner_timer.stop()

    def pulse_active_rows(self):
        # A tiny glyph alternation provides progress feedback without repaint-heavy effects.
        for row in self.rows:
            if row.state == "downloading":
                row.symbol.setText(icon("activity") if row.symbol.text() == icon("link") else icon("link"))

    def update_progress(self, current: int, total: int):
        target = round(current * 100 / max(total, 1))
        self.animate_progress(target)
        self.set_status(f"Working through {current} of {total}", "busy")

    def animate_progress(self, target: int):
        self.progress_animation.stop()
        self.progress_animation.setStartValue(self.progress_bar.value())
        self.progress_animation.setEndValue(max(0, min(100, target)))
        self.progress_animation.start()

    def add_history_entry(self, row: ActivityRow, success: bool, detail: str):
        if row.history_saved:
            return
        row.history_saved = True
        self.history_records.insert(0, {
            "title": row.title_text,
            "url": row.url,
            "success": bool(success),
            "detail": detail[:240],
            "folder": self.download_folder,
            "when": datetime.now().astimezone().strftime("%b %d · %I:%M %p"),
        })
        self.history_records = self.history_records[:30]
        self.settings.setValue("history", json.dumps(self.history_records, ensure_ascii=False))
        self.render_history()

    def render_history(self):
        while self.history_layout.count():
            item = self.history_layout.takeAt(0)
            widget = item.widget()
            if widget is self.history_empty:
                continue
            if widget:
                widget.deleteLater()
        self.history_layout.addWidget(self.history_empty)
        self.history_layout.addStretch(1)
        if self.history_records:
            self.history_empty.hide()
            for record in self.history_records:
                history_row = HistoryRow(record, self.open_history_folder, self.history_surface)
                self.history_layout.insertWidget(self.history_layout.count() - 1, history_row)
        else:
            self.history_empty.show()
        if hasattr(self, "activity_tabs"):
            self.activity_tabs.setTabText(1, f"History · {len(self.history_records)}")

    def clear_history(self):
        self.history_records.clear()
        self.settings.setValue("history", "[]")
        self.render_history()

    def open_history_folder(self, folder: str):
        path = Path(folder).expanduser()
        if path.is_dir():
            QDesktopServices.openUrl(QUrl.fromLocalFile(str(path)))
            self.set_status("Opened the save folder", "success")
        else:
            self.set_status("That save folder can’t be found", "error")

    def finish_download(self, success: bool, message: str):
        self.spinner_timer.stop()
        self.download_finished = True
        unresolved = [row for row in self.rows if not row.removed and row.state in ("queued", "downloading")]
        for row in unresolved:
            detail = message if message.startswith("Cannot create the save folder") else "Download could not be completed. Check the save folder and try again."
            row.set_state("failed", detail)
            self.add_history_entry(row, False, detail)
        self.retry_button.setEnabled(False)
        if success and any(row.state == "complete" for row in self.rows):
            self.animate_progress(100)
            self.set_status("Downloads finished", "success")
        elif success:
            self.set_status("Queue cleared", "ready")
        else:
            self.set_status(message, "error")
    def on_worker_thread_finished(self):
        QTimer.singleShot(60, self.finalize_worker_thread)

    def finalize_worker_thread(self):
        if not self.download_finished:
            self.finish_download(False, "The download worker stopped unexpectedly.")
        self.enable_download_controls()

    def enable_download_controls(self):
        self.start_button.setEnabled(True)
        self.start_button.setText("Start download")
        set_button_glyph(self.start_button, "download", self.theme_colors["accent_text"], 11)
        self.retry_button.setEnabled(any(row.state == "failed" and row.retryable and not row.removed for row in self.rows))


def run_bundled_backend(name: str, arguments: list[str]) -> int:
    """Run a downloader entry point when this app is re-invoked by PyInstaller."""
    if name not in ("yt-dlp", "spotdl"):
        print(f"Unknown bundled backend: {name}", file=sys.stderr)
        return 2

    # Both libraries read CLI arguments from sys.argv. A windowed executable
    # has no console streams by default; the parent downloader process captures
    # stdout/stderr through pipes, so restore Python wrappers for those handles.
    sys.argv = [name, *arguments]
    bundled_dir = getattr(sys, "_MEIPASS", None)
    if getattr(sys, "frozen", False) and bundled_dir:
        os.environ["PATH"] = str(bundled_dir) + os.pathsep + os.environ.get("PATH", "")
    if sys.stdout is None:
        sys.stdout = os.fdopen(os.dup(1), "w", encoding="utf-8", errors="replace")
    if sys.stderr is None:
        sys.stderr = os.fdopen(os.dup(2), "w", encoding="utf-8", errors="replace")
    try:
        if name == "yt-dlp":
            from yt_dlp import main as entry_point
        else:
            from spotdl import console_entry_point as entry_point
        result = entry_point()
    except SystemExit as exc:
        result = exc.code
    except Exception as exc:
        print(f"{name} backend could not start: {exc}", file=sys.stderr)
        return 1
    if result is None:
        return 0
    return result if isinstance(result, int) else 0


def main() -> int:
    if len(sys.argv) >= 3 and sys.argv[1] == "--yank-backend":
        return run_bundled_backend(sys.argv[2], sys.argv[3:])
    app = QApplication(sys.argv)
    app.setApplicationName(APP_NAME)
    system_font = QFontDatabase.systemFont(QFontDatabase.SystemFont.GeneralFont)
    system_font.setPointSize(10)
    app.setFont(system_font)
    window = YankApp()
    window.show()
    if "--smoke-test" in sys.argv:
        QTimer.singleShot(1200, app.quit)
    return app.exec()


if __name__ == "__main__":
    raise SystemExit(main())

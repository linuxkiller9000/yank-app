# Yank MB3 — combined source folder

This folder contains the Yank MB3 1.1.0 desktop app source and the command-line version. Original source filenames are kept, with convenient launchers for Windows.

## Desktop app

Install Python 3.10 or later. In Command Prompt, open this folder and run:

```bat
python -m pip install -r requirements.txt
python yank-mb3.py
```

The `yank-mb3.py` file starts the desktop app in `yanked_app.py`.

## Command-line version

The command-line source is `yank-mb3-cl.py`; `Yank-MB3-CMD.py` is a matching copy. Run it with:

```bat
python -m pip install -r requirements.txt
python Yank-MB3-CMD.py
```

Or double-click `Launch-Yank-CMD.bat` on Windows.

The command-line downloader also needs `yt-dlp`, `spotdl`, and `ffmpeg` available on PATH. The Python requirements install PyQt6, yt-dlp, and spotdl; install FFmpeg separately if it is not already installed.

## Build the Windows app

See `build-exe.ps1` and the original project README instructions. The included `Launch-Yank-MB3.bat` is the source app launcher, not a prebuilt executable.

The included test scripts exercise local UI and mocked download behavior; they do not test live downloads.

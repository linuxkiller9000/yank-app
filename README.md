# Yank

<p align="center"><img src="assets/icon-256.png" width="96" alt="Yank icon"></p>

**Yank MB3 1.1.0** is a small desktop app that downloads audio from YouTube and Spotify links. Paste links, pick a folder, press **Start download**. It keeps a queue, a history, and has light and dark themes.

Under the hood: [yt-dlp](https://github.com/yt-dlp/yt-dlp) for YouTube, [spotdl](https://github.com/spotDL/spotify-downloader) for Spotify (with a YouTube search through yt-dlp as the fallback), and [ffmpeg](https://ffmpeg.org/) for converting to MP3, M4A, Opus or FLAC. The window is written with Qt (PyQt6).

## Screenshots

Rendered from the app itself, offscreen, with demo data (`tools/render_screenshots.py`).

| Queue (light) | Queue (dark) |
| --- | --- |
| ![Queue, light theme](docs/queue-light.png) | ![Queue, dark theme](docs/queue-dark.png) |
| **Start (light)** | **History (dark)** |
| ![Start screen](docs/main-light.png) | ![History](docs/history-dark.png) |

![Audio preferences](docs/settings-dark.png)

## Install on Arch Linux

You need `python-pyqt6`, `qt6-wayland`, `yt-dlp` and `ffmpeg`, all in the normal repos (a few MB). Then, in a checkout of this repo:

```sh
./build.sh               # build the package from this folder and install it (asks for sudo)
yank                     # or start "Yank" from your launcher
```

The package puts `yank` in `/usr/bin`, a desktop entry and the icon in the usual places. Nothing is downloaded by the script itself.

Other flags:

```sh
./build.sh --run              # run from this folder, nothing installed, no root
./build.sh --run --smoke-test # open the window for a second and quit
./build.sh --no-install       # only build yank-1.1.0-1-any.pkg.tar.zst here
./build.sh --test             # offscreen tests
./build.sh --uninstall        # remove it (settings in ~/.config/yank are kept)
./build.sh --help
```

`build.sh` stops with a plain message if `makepkg`, `ffmpeg`, `yt-dlp`, PyQt6 or a repo file is missing, and refuses to run as root.

To get the checkout on a small data plan, use `git clone --depth 1 https://github.com/linuxkiller9000/yank` (the repo is well under 2 MB).

### Without installing anything (self-contained build)

The **linux-bundle** workflow (Actions tab, "Run workflow") builds `yank-linux-x86_64.tar.gz` with Python, Qt, yt-dlp and spotdl inside. It is a large file (roughly 200 MB), so it is not attached to releases. It only needs `ffmpeg` from your package manager:

```sh
tar xzf yank-linux-x86_64.tar.gz && ./Yank/Yank
```

### From pip (any distro)

```sh
python -m venv .venv && . .venv/bin/activate
pip install -r requirements.txt
python yank-mb3.py
```

## Spotify and Python 3.14

spotdl 4.x does not install on Python 3.14, which is what Arch ships. On Arch, Yank therefore works with YouTube links out of the box, and a Spotify link is looked up as a YouTube search through yt-dlp (the app's built-in fallback, so the audio can differ from the Spotify master). If you want real spotdl, run Yank from a Python 3.10 to 3.13 environment with `pip install spotdl`, or use the self-contained build, which ships Python 3.12.

## Windows

Windows is kept from the original package and is not tested here. Files are in `windows/`:

- `Launch-Yank-MB3.bat` starts the app with Python and PyQt6 installed (`pip install -r requirements.txt`).
- `build-exe.ps1` builds a portable `.exe` with PyInstaller. FFmpeg and FFprobe must be on PATH.
- `Launch-Yank-CMD.bat` starts the command-line version.

Paths in these two scripts were adjusted for the new folder layout and have not been run.

## Layout

| Path | What |
| --- | --- |
| `yanked_app.py` | the app (window, queue, history, themes, download worker) |
| `yank-mb3.py` | entry point |
| `cli/yank-mb3-cl.py` | the original command-line variant (needs `spotdl`, `yt-dlp`, `ffmpeg` on PATH) |
| `assets/` | icon (SVG master, PNG, ICO) |
| `packaging/` | PKGBUILD, desktop entry, launcher |
| `tests/` | offscreen tests (`tests/run_tests.sh`) |
| `windows/` | original Windows launchers and build script |
| `docs/` | screenshots, and the original README from the source package |

## What changed from the original package

The source came as a zip named Yank-MB3-All-in-One. This repo keeps `yanked_app.py` as the app and changes only:

- the icon loader also finds the icon in `assets/` and the PNG (the ICO still works);
- spotdl is optional in `requirements.txt` (Python 3.14);
- the duplicate `Yank-MB3-CMD.py` was dropped (it was byte-identical to `yank-mb3-cl.py`);
- files moved into folders; Arch packaging, `build.sh`, CI, tests helper script and screenshots were added.

## Tested and untested

Tested in CI on Arch Linux (container, offscreen Qt): `build.sh` help and failure paths, the original two UI tests plus a CLI check, running from source, building the package, installing it, `yank --smoke-test`, uninstalling. Downloads are covered only with a mocked worker.

Not tested: a real download from YouTube or Spotify, a real Wayland (niri) session, real audio output, and everything on Windows.

## Provenance and licence

**The original author of this app is unknown to the person who put this repo together.** The files were collected, not written for this repo, and they carry no licence or copyright notice. This repo therefore does **not** declare a licence and nobody should assume one. If you know the author, or you are the author, please open an issue. The owner of this repo can choose a licence once the origin is clear.

One thing to settle when choosing a licence: PyQt6 is GPL v3 (or commercial), so an app that imports it and is distributed has to be GPL-compatible, or move to PySide6 (LGPL). That is why Yank stays on PyQt6 for now: the app and its tests are written against it, Arch packages it, and porting would be an untested rewrite of signals and properties for no gain today.

The app depends on yt-dlp (Unlicense), spotdl (MIT), PyQt6 (GPL v3 or commercial) and ffmpeg (LGPL/GPL), none of which are bundled in the source tree. The original README is kept at `docs/ORIGINAL-README.md`.

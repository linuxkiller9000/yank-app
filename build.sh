#!/usr/bin/env bash
# build.sh: build, install, run or remove Yank on Arch Linux.
#
#   ./build.sh              build the package from this checkout and install it (sudo)
#   ./build.sh --no-install only build yank-<version>-any.pkg.tar.zst here
#   ./build.sh --run [ARGS] run from this checkout, nothing installed, no root
#   ./build.sh --test       run the offscreen tests, no root
#   ./build.sh --uninstall  remove the installed package (sudo)
#   ./build.sh --help
#
# Nothing is downloaded by this script. Dependencies come from pacman:
#   sudo pacman -S python-pyqt6 qt6-wayland yt-dlp ffmpeg
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
prog="${0##*/}"

die() { printf '%s: error: %s\n' "$prog" "$*" >&2; exit 1; }
note() { printf '%s\n' "$*"; }

usage() {
    sed -n '2,12p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
}

need_not_root() {
    [ "$(id -u)" -ne 0 ] || die "do not run this as root. It asks for sudo only when it installs or removes the package."
}

need_cmd() {
    command -v "$1" >/dev/null 2>&1 || die "'$1' is missing. $2"
}

need_files() {
    local f
    for f in yanked_app.py yank-mb3.py assets/icon.svg assets/icon-master.png assets/icon.ico \
             packaging/PKGBUILD packaging/yank.desktop packaging/yank.sh; do
        [ -f "$here/$f" ] || die "'$f' is missing from $here. Use a full checkout of the repo."
    done
}

check_runtime() {
    need_cmd python3 "Install it: sudo pacman -S python"
    need_cmd ffmpeg "Install it: sudo pacman -S ffmpeg"
    python3 -c 'import PyQt6.QtWidgets' 2>/dev/null \
        || die "PyQt6 is missing for $(command -v python3). Install it: sudo pacman -S python-pyqt6 qt6-wayland"
    if ! command -v yt-dlp >/dev/null 2>&1 && ! python3 -c 'import yt_dlp' 2>/dev/null; then
        die "yt-dlp is missing. Install it: sudo pacman -S yt-dlp"
    fi
}

do_build() {
    need_files
    need_cmd makepkg "Install it: sudo pacman -S base-devel"
    local out="${PWD}"
    ( cd "$here/packaging" && YANK_SRC="$here" PKGDEST="$out" BUILDDIR="$(mktemp -d)" \
        makepkg -f --nodeps $1 ) || die "makepkg failed. Read its output above."
}

mode=install
args=()
while [ $# -gt 0 ]; do
    case "$1" in
        -h|--help) usage; exit 0 ;;
        --no-install) mode=build; shift ;;
        --run) mode=run; shift; args=("$@"); break ;;
        --test) mode=test; shift ;;
        --uninstall) mode=uninstall; shift ;;
        *) usage >&2; die "unknown option '$1'" ;;
    esac
done

case "$mode" in
    run)
        need_not_root
        need_files
        check_runtime
        exec python3 "$here/yank-mb3.py" "${args[@]}"
        ;;
    test)
        need_not_root
        check_runtime
        exec "$here/tests/run_tests.sh"
        ;;
    build)
        need_not_root
        do_build ""
        note "Built: $(ls -1t "$PWD"/yank-*-any.pkg.tar.zst | head -n1)"
        ;;
    install)
        need_not_root
        need_cmd sudo "Install it: sudo pacman -S sudo"
        # makepkg -si installs the package and fetches its dependencies with pacman.
        need_files
        need_cmd makepkg "Install it: sudo pacman -S base-devel"
        out="$PWD"
        ( cd "$here/packaging" && YANK_SRC="$here" PKGDEST="$out" BUILDDIR="$(mktemp -d)" \
            makepkg -fsi ) || die "build or install failed. Read the output above."
        note "Installed. Start it from your launcher, or run: yank"
        ;;
    uninstall)
        need_not_root
        need_cmd sudo "Install it: sudo pacman -S sudo"
        pacman -Qq yank >/dev/null 2>&1 || die "the 'yank' package is not installed."
        sudo pacman -Rns yank || die "removal failed."
        note "Removed. Your settings and history in ~/.config/yank are kept."
        ;;
esac

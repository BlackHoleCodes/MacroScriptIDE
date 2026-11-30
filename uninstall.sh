#!/usr/bin/env bash
#
# Removes MacroScript IDE installed by install.sh.
#
#   ./uninstall.sh              Remove the install of the current user.
#   sudo ./uninstall.sh --system
#                               Remove the install for every user.
#   --purge                     Also remove the IDE settings (theme, recent projects,
#                               window size) of the current user.
#
# Your projects and .ms files are never touched. install.sh copies this script into the
# install folder, so it also works after the source folder is gone.

set -euo pipefail

readonly APP_ID="macroscript-ide"
readonly APP_NAME="MacroScript IDE"
readonly MANIFEST_NAME="install-manifest.txt"
# Where java.util.prefs keeps the IDE settings of a user (the package of IdeSettings).
readonly SETTINGS_DIR="$HOME/.java/.userPrefs/com/blackholecodes/macroscript"

usage() {
    cat <<EOF
Usage: ./uninstall.sh [--system] [--purge] [--help]

  (no option)  Remove the install of the current user, in ~/.local.
  --system     Remove the install for every user, in /opt and /usr. Run with sudo.
  --purge      Also remove your IDE settings (theme, recent projects). Projects are kept.
  --help       Show this text.
EOF
}

say() { printf '%s\n' "$*"; }
fail() { printf 'Error: %s\n' "$*" >&2; exit 1; }

system_install=false
purge=false
for argument in "$@"; do
    case "$argument" in
        --system) system_install=true ;;
        --purge) purge=true ;;
        -h|--help) usage; exit 0 ;;
        *) usage >&2; fail "Unknown option: $argument" ;;
    esac
done

if $system_install; then
    [ "$(id -u)" -eq 0 ] || fail "--system removes the install for every user and needs root. Run: sudo $0 --system"
    app_dir="/opt/$APP_ID"
    bin_dir="/usr/local/bin"
    share_dir="/usr/share"
else
    share_dir="${XDG_DATA_HOME:-$HOME/.local/share}"
    app_dir="$share_dir/$APP_ID"
    bin_dir="$HOME/.local/bin"
fi
applications_dir="$share_dir/applications"
icon_root="$share_dir/icons/hicolor"

# The files an install makes. Used when the manifest is missing or damaged.
default_files=(
    "$app_dir/$APP_ID.jar"
    "$app_dir/uninstall.sh"
    "$bin_dir/macroscript"
    "$applications_dir/$APP_ID.desktop"
    "$icon_root/scalable/apps/$APP_ID.svg"
)

# Only files in the install locations are removed, whatever the manifest says.
is_install_location() {
    case "$1" in
        "$app_dir"/*|"$bin_dir"/*|"$applications_dir"/*|"$icon_root"/*) return 0 ;;
        *) return 1 ;;
    esac
}

files=()
manifest="$app_dir/$MANIFEST_NAME"
if [ -f "$manifest" ]; then
    while IFS= read -r line; do
        case "$line" in ''|'#'*) continue ;; esac
        files+=("$line")
    done <"$manifest"
else
    files=("${default_files[@]}")
fi

removed=0
for file in "${files[@]}"; do
    if ! is_install_location "$file"; then
        say "Skipped (not an install location): $file"
        continue
    fi
    if [ -f "$file" ] || [ -L "$file" ]; then
        rm -f -- "$file"
        say "Removed $file"
        removed=$((removed + 1))
    fi
done

if [ -f "$manifest" ]; then
    rm -f -- "$manifest"
fi
# Remove the program folder only when nothing else is in it.
if [ -d "$app_dir" ]; then
    if rmdir -- "$app_dir" 2>/dev/null; then
        say "Removed $app_dir"
    else
        say "Kept $app_dir: it has files that the installer did not put there."
    fi
fi

# Let the desktop drop the menu entry and icon. These tools are optional.
if [ "$removed" -gt 0 ]; then
    if command -v update-desktop-database >/dev/null 2>&1 && [ -d "$applications_dir" ]; then
        update-desktop-database -q "$applications_dir" 2>/dev/null || true
    fi
    if command -v gtk-update-icon-cache >/dev/null 2>&1 && [ -d "$icon_root" ]; then
        gtk-update-icon-cache -q -t "$icon_root" 2>/dev/null || true
    fi
fi

if $purge; then
    if [ -d "$SETTINGS_DIR" ]; then
        rm -rf -- "$SETTINGS_DIR"
        say "Removed the IDE settings in $SETTINGS_DIR"
    else
        say "No IDE settings to remove."
    fi
fi

say ""
if [ "$removed" -eq 0 ]; then
    say "$APP_NAME was not installed in $app_dir. Nothing was removed."
    if ! $system_install && [ -d "/opt/$APP_ID" ]; then
        say "There is an install for every user in /opt/$APP_ID. Remove it with: sudo $0 --system"
    fi
else
    say "$APP_NAME is uninstalled. Your projects were not touched."
    if ! $purge; then
        say "Your IDE settings were kept. Run with --purge to remove them too."
    fi
fi

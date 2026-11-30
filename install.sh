#!/usr/bin/env bash
#
# Installs MacroScript IDE on Linux.
#
#   ./install.sh            Install for the current user (no root needed):
#                             ~/.local/share/macroscript-ide/   the program
#                             ~/.local/bin/macroscript          the command
#                             a menu entry and an icon
#   sudo ./install.sh --system
#                           Install for every user:
#                             /opt/macroscript-ide/, /usr/local/bin/macroscript,
#                             a menu entry and an icon in /usr/share
#
# The jar is built first if target/ does not have one. Running the script again
# replaces an earlier install (an upgrade). Remove it with ./uninstall.sh.

set -euo pipefail

readonly APP_ID="macroscript-ide"
readonly APP_NAME="MacroScript IDE"
readonly COMMAND_NAME="macroscript"
readonly MIN_JAVA_VERSION=21
# Swing names the window after the main class; this lets the desktop group the window with the menu entry.
readonly WINDOW_CLASS="com-blackholecodes-macroscript-Main"
readonly MANIFEST_NAME="install-manifest.txt"

SOURCE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly SOURCE_DIR

usage() {
    cat <<EOF
Usage: ./install.sh [--system] [--help]

  (no option)  Install for the current user, in ~/.local. No root needed.
  --system     Install for every user, in /opt and /usr. Run with sudo.
  --help       Show this text.
EOF
}

say() { printf '%s\n' "$*"; }
fail() { printf 'Error: %s\n' "$*" >&2; exit 1; }

# ----- options -----------------------------------------------------------------------

system_install=false
for argument in "$@"; do
    case "$argument" in
        --system) system_install=true ;;
        -h|--help) usage; exit 0 ;;
        *) usage >&2; fail "Unknown option: $argument" ;;
    esac
done

if $system_install; then
    [ "$(id -u)" -eq 0 ] || fail "--system installs for every user and needs root. Run: sudo ./install.sh --system"
    app_dir="/opt/$APP_ID"
    bin_dir="/usr/local/bin"
    share_dir="/usr/share"
else
    if [ "$(id -u)" -eq 0 ]; then
        say "Note: you are root, so this installs for the root user only. Use --system to install for every user."
    fi
    share_dir="${XDG_DATA_HOME:-$HOME/.local/share}"
    app_dir="$share_dir/$APP_ID"
    bin_dir="$HOME/.local/bin"
fi
applications_dir="$share_dir/applications"
icon_dir="$share_dir/icons/hicolor/scalable/apps"

# ----- checks ------------------------------------------------------------------------

check_java() {
    command -v java >/dev/null 2>&1 \
        || fail "Java was not found. Install Java $MIN_JAVA_VERSION or newer, for example: sudo apt install openjdk-$MIN_JAVA_VERSION-jre"
    # The first line looks like: openjdk version "21.0.12" ... (or "1.8.0_x" for Java 8).
    local version_line major minor
    version_line="$(java -version 2>&1 | grep -m1 'version')"
    major="$(printf '%s' "$version_line" | sed -E 's/.*version "([0-9]+)(\.([0-9]+))?.*/\1 \3/')"
    read -r major minor <<<"$major"
    [ "$major" = "1" ] && major="$minor"
    [[ "$major" =~ ^[0-9]+$ ]] || fail "Could not read the Java version from: $version_line"
    [ "$major" -ge "$MIN_JAVA_VERSION" ] \
        || fail "Java $major is installed, but MacroScript IDE needs Java $MIN_JAVA_VERSION or newer."
}

# Prints the path of the built jar, building it first when there is none.
find_or_build_jar() {
    local jar
    jar="$(find "$SOURCE_DIR/target" -maxdepth 1 -name "$APP_ID-*.jar" ! -name 'original-*' 2>/dev/null | sort | tail -n 1)"
    if [ -z "$jar" ]; then
        [ -x "$SOURCE_DIR/mvnw" ] || fail "No built jar in target/ and no ./mvnw to build one."
        say "Building MacroScript IDE (the first build downloads Maven and the libraries)..." >&2
        (cd "$SOURCE_DIR" && ./mvnw -q package -DskipTests) >&2 || fail "The build failed. Run ./mvnw package to see why."
        jar="$(find "$SOURCE_DIR/target" -maxdepth 1 -name "$APP_ID-*.jar" ! -name 'original-*' | sort | tail -n 1)"
        [ -n "$jar" ] || fail "The build finished but made no jar in target/."
    fi
    printf '%s\n' "$jar"
}

check_java
jar="$(find_or_build_jar)"

# ----- install -----------------------------------------------------------------------

if [ -f "$app_dir/$MANIFEST_NAME" ]; then
    say "Replacing the existing install in $app_dir"
fi

mkdir -p "$app_dir" "$bin_dir" "$applications_dir" "$icon_dir"
installed=()

install -m 644 "$jar" "$app_dir/$APP_ID.jar"
installed+=("$app_dir/$APP_ID.jar")

# Kept with the program, so it can be removed after the source folder is gone.
install -m 755 "$SOURCE_DIR/uninstall.sh" "$app_dir/uninstall.sh"
installed+=("$app_dir/uninstall.sh")

launcher="$bin_dir/$COMMAND_NAME"
cat >"$launcher" <<EOF
#!/bin/sh
# Starts MacroScript IDE. With "compile" or "decompile" it runs on the command line.
# Installed by install.sh; remove with $app_dir/uninstall.sh
if [ -n "\${JAVA_HOME:-}" ] && [ -x "\$JAVA_HOME/bin/java" ]; then
    JAVA="\$JAVA_HOME/bin/java"
else
    JAVA=java
fi
exec "\$JAVA" -jar "$app_dir/$APP_ID.jar" "\$@"
EOF
chmod 755 "$launcher"
installed+=("$launcher")

install -m 644 "$SOURCE_DIR/packaging/$APP_ID.svg" "$icon_dir/$APP_ID.svg"
installed+=("$icon_dir/$APP_ID.svg")

desktop_file="$applications_dir/$APP_ID.desktop"
cat >"$desktop_file" <<EOF
[Desktop Entry]
Type=Application
Name=$APP_NAME
GenericName=MacroDroid Macro Editor
Comment=Write MacroDroid macros as code and compile them to importable JSON
Exec="$launcher"
Icon=$APP_ID
Terminal=false
Categories=Development;IDE;
Keywords=MacroDroid;macro;MacroScript;compiler;
StartupWMClass=$WINDOW_CLASS
EOF
chmod 644 "$desktop_file"
installed+=("$desktop_file")

# The list of installed files, which uninstall.sh reads.
{
    say "# Files installed by MacroScript IDE's install.sh. uninstall.sh removes them."
    printf '%s\n' "${installed[@]}"
} >"$app_dir/$MANIFEST_NAME"

# Let the desktop see the new menu entry and icon. These tools are optional.
command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database -q "$applications_dir" || true
command -v gtk-update-icon-cache >/dev/null 2>&1 && gtk-update-icon-cache -q -t "$share_dir/icons/hicolor" || true

# ----- report ------------------------------------------------------------------------

say ""
say "$APP_NAME is installed."
say "  Program:   $app_dir"
say "  Command:   $launcher"
say "  Menu:      $APP_NAME (under Development)"
say ""
say "Start it from the menu, or run: $COMMAND_NAME"
say "Compile from a terminal:        $COMMAND_NAME compile <file.ms | folder>"
say "Uninstall with:                 $app_dir/uninstall.sh$($system_install && printf ' --system')"

case ":$PATH:" in
    *":$bin_dir:"*) ;;
    *)
        say ""
        say "Note: $bin_dir is not on your PATH, so the '$COMMAND_NAME' command will not be found yet."
        say "Add this line to ~/.bashrc (or your shell's start file), then open a new terminal:"
        say "  export PATH=\"$bin_dir:\$PATH\""
        ;;
esac

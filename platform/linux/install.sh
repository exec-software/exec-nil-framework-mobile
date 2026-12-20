#!/bin/sh
# Adds this program to your applications menu, for your user only.
#   ./install.sh            install, or replace an earlier version
#   ./install.sh --remove   remove it again; files it saved are kept
set -eu
name='@NAME@'
identifier='@IDENTIFIER@'
label='@LABEL@'
here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
data=${XDG_DATA_HOME:-}
case $data in /*) ;; *) data=$HOME/.local/share ;; esac
program=$data/nil-apps/$identifier
entry=$data/applications/$name.desktop
icon=$data/icons/hicolor/256x256/apps/$identifier.png

if [ "${1:-}" = --remove ]; then
  rm -rf -- "$program"
  rm -f -- "$entry" "$icon"
  echo "Removed $name."
  exit 0
fi
if [ "$here" = "$program" ]; then
  echo "It is already installed; run the install.sh of the new version." >&2
  exit 1
fi
mkdir -p -- "$data/applications" "${program%/*}"
rm -rf -- "$program"
mkdir -- "$program"
for file in "$name" install.sh "$name.png" assets; do
  if [ -e "$here/$file" ]; then cp -R -- "$here/$file" "$program/"; fi
done
if [ -f "$here/$name.png" ]; then
  mkdir -p -- "${icon%/*}"
  cp -- "$here/$name.png" "$icon"
fi
# Desktop entries quote a path and escape these characters in it.
quoted=$(printf '%s' "$program/$name" | sed -e 's/["`$\\]/\\&/g' -e 's/\\/\\\\/g' -e 's/%/%%/g')
cat > "$entry" <<END
[Desktop Entry]
Type=Application
Name=$label
Exec="$quoted"
Icon=$identifier
StartupWMClass=$name
Categories=Utility;
END
if command -v update-desktop-database >/dev/null 2>&1; then update-desktop-database -q "$data/applications" || true; fi
echo "Installed $name in $program."

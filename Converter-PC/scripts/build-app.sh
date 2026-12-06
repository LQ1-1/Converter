#!/bin/sh
set -eu

cd "$(dirname "$0")/.."
swift build -c release --product Converter
bin_dir=$(swift build -c release --show-bin-path)
app_dir="$PWD/.build/Converter.app"

mkdir -p "$app_dir/Contents/MacOS" "$app_dir/Contents/Resources"
install -m 755 "$bin_dir/Converter" "$app_dir/Contents/MacOS/Converter"
install -m 644 Packaging/Info.plist "$app_dir/Contents/Info.plist"
install -m 644 Sources/Converter/Resources/AppIcon.icns "$app_dir/Contents/Resources/AppIcon.icns"
codesign --force --sign - "$app_dir"
printf '%s\n' "$app_dir"

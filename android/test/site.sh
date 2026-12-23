#!/bin/bash
# the app's own page with sample data instead of Firebase
set -e
cd "$(dirname "$0")/../.."
mkdir -p "$1"; cp *.webp *.png manifest.webmanifest sw.js android/test/demo.js "$1"
sed -e 's#<script src="https://www.gstatic.com/firebasejs/[^"]*app-compat.js"></script>#<script src="demo.js"></script>#' -e '/firebasejs/d' index.html > "$1/index.html"
grep -q 'demo.js' "$1/index.html"

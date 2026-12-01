#!/usr/bin/env bash
# Assembles the extension in firefox/dist (the radar library is shared with the web app at the repo root).
# Usage: firefox/build.sh [version]   e.g. firefox/build.sh 1.0.42
set -euo pipefail
cd "$(dirname "$0")"
rm -rf dist && mkdir -p dist
cp -r manifest.json popup.html popup.css popup.js shared.js background.js icons dist/
cp ../leaflet.js ../leaflet.css dist/
if [ -n "${1:-}" ]; then
  python3 - "$1" <<'PY'
import json, sys
p = 'dist/manifest.json'; m = json.load(open(p, encoding='utf-8'))
m['version'] = sys.argv[1]
json.dump(m, open(p, 'w', encoding='utf-8'), ensure_ascii=False, indent=2)
PY
fi
echo "Built firefox/dist ($(python3 -c "import json;print(json.load(open('dist/manifest.json'))['version'])"))"

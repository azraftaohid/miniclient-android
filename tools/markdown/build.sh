#!/usr/bin/env bash
# Builds app/src/main/assets/markdown. With --check, only tells whether the committed files are up to date (G-8).
set -euo pipefail
cd "$(dirname "$0")"
assets=../../app/src/main/assets/markdown

case "${1:-}" in
  "" | --check) ;;
  *) echo "Usage: build.sh [--check]" >&2; exit 2 ;;
esac
command -v npm >/dev/null || { echo "Node.js is needed. See docs/TARGET_BLUEPRINT.md, section 7.1" >&2; exit 1; }

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

cat package.json package-lock.json > "$work/installed"
if [ ! -f node_modules/.installed ] || ! cmp -s "$work/installed" node_modules/.installed; then
  npm ci --ignore-scripts --no-audit --no-fund --cache .npm-cache
  cp "$work/installed" node_modules/.installed
fi

fresh="$work/fresh"
mkdir "$fresh"
node build.js "$fresh"

if [ "${1:-}" = --check ]; then
  if ! diff -rq "$assets" "$fresh"; then
    echo "The Markdown assets do not match tools/markdown. Run tools/markdown/build.sh and commit the result." >&2
    exit 1
  fi
else
  rm -rf "$assets"
  mkdir -p "$assets"
  cp -r "$fresh"/. "$assets"
fi

#!/usr/bin/env bash
# Downloads upstream miniserve 0.35.0 for the contract tests and checks its SHA-256.
# Does nothing if the right binary is already there.
set -euo pipefail

VERSION=0.35.0
DEST="$HOME/.cache/miniclient/miniserve-$VERSION"

case "$(uname -s)-$(uname -m)" in
  Linux-aarch64 | Linux-arm64)
    TARGET=aarch64-unknown-linux-musl
    SHA256=732b1d5b30a3903580cee9ca24b2ff04ba2a5c78fa1ba6579dc5154fc431b40a
    ;;
  Linux-x86_64)
    TARGET=x86_64-unknown-linux-musl
    SHA256=c630ee030d5d9d83c88c5cc72f43ae215b0c214d64fd7afc92244fe369af2964
    ;;
  *)
    echo "No upstream miniserve binary is known for $(uname -s) $(uname -m)" >&2
    exit 1
    ;;
esac

has_expected_hash() { echo "$SHA256  $1" | sha256sum --check --status; }

if [ -f "$DEST" ] && has_expected_hash "$DEST"; then
  chmod +x "$DEST"
  echo "Already present: $DEST"
  exit 0
fi

mkdir -p "$(dirname "$DEST")"
TMP=$(mktemp "$DEST.XXXXXX")
trap 'rm -f "$TMP"' EXIT
curl --fail --silent --show-error --location --retry 3 --output "$TMP" \
  "https://github.com/svenstaro/miniserve/releases/download/v$VERSION/miniserve-$VERSION-$TARGET"
if ! has_expected_hash "$TMP"; then
  echo "SHA-256 mismatch for miniserve $VERSION ($TARGET). Expected $SHA256." >&2
  exit 1
fi
chmod 755 "$TMP"
mv "$TMP" "$DEST"
echo "Downloaded: $DEST"

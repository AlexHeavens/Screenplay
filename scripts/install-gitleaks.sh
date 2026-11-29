#!/bin/bash
# Install the gitleaks release that CI uses into a directory (default ~/.local/bin). The pin
# and the checksum-checked installer live in AlexHeavens/ci-actions; this fetches both at the
# commit .github/workflows/gitleaks.yml names, so Dependabot's bump of that line moves CI, the
# pre-commit hook and setup.sh together.
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEST="${1:-$HOME/.local/bin}"

sha=$(sed -nE 's|.*uses: AlexHeavens/ci-actions/gitleaks@([0-9a-f]{40}).*|\1|p' "$REPO_DIR/.github/workflows/gitleaks.yml")
[ -n "$sha" ] || { echo "no ci-actions/gitleaks commit in .github/workflows/gitleaks.yml" >&2; exit 1; }

workdir=$(mktemp -d)
trap 'rm -rf "$workdir"' EXIT
for file in install.sh Dockerfile; do
    curl --fail --silent --show-error --location --output "$workdir/$file" \
        "https://raw.githubusercontent.com/AlexHeavens/ci-actions/$sha/gitleaks/$file"
done
chmod +x "$workdir/install.sh"
"$workdir/install.sh" "$DEST"

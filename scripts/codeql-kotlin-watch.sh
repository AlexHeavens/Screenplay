#!/usr/bin/env bash
# Opens one issue when CodeQL's supported-versions list reaches the Kotlin release we wait for.
# Dependabot cannot wait on another tool, so this is the reminder. DRY_RUN=1 prints instead.
set -euo pipefail

want=2.5
url=https://raw.githubusercontent.com/github/codeql/main/docs/codeql/reusables/supported-versions-compilers.rst
title="CodeQL now supports Kotlin $want"

# The list has a row like: Kotlin,"Kotlin 1.8.0 to 2.4.2\ *x*",...
highest="$(curl --fail --silent --show-error --location --retry 3 "$url" |
	sed --quiet --regexp-extended 's/.*"Kotlin [0-9.]+ to ([0-9]+\.[0-9]+).*/\1/p')"
if [[ -z "$highest" ]]; then
	echo "codeql-kotlin-watch: no Kotlin row found in $url" >&2
	exit 1
fi
if [[ "$(printf '%s\n%s\n' "$want" "$highest" | sort --version-sort | head --lines=1)" != "$want" ]]; then
	echo "CodeQL lists Kotlin up to $highest.x; still waiting for $want."
	exit 0
fi

body="CodeQL lists Kotlin up to $highest.x. Comment \`@dependabot reopen\` on #30, which also holds the code changes Kotlin $want needs. Then delete this script and its workflow."
if [[ -n "${DRY_RUN:-}" ]]; then
	printf '%s\n%s\n' "$title" "$body"
elif [[ -z "$(gh issue list --state all --search "in:title \"$title\"" --json number --jq '.[].number')" ]]; then
	gh issue create --title "$title" --body "*Claude Code authored*

$body" --assignee AlexHeavens
fi

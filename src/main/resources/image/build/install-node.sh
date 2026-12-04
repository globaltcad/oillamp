#!/usr/bin/env bash
# Installs Node.js from NodeSource, because Debian trixie's version is too old for the agent harnesses.
set -Eeuo pipefail
major="${1:-24}"
setup_script=$(mktemp)
trap 'rm -f "$setup_script"' EXIT
curl -fsSL --write-out '%{stderr}%{onerror}oillamp required download: curl (%{exitcode})\n' \
    -o "$setup_script" "https://deb.nodesource.com/setup_${major}.x"
bash "$setup_script"
apt-get install -y --no-install-recommends nodejs
# NodeSource setup can exit successfully on error, leaving APT to install Debian's version.
# Only a numeric major can be checked; NodeSource also offers `lts` and `current`.
version=$(node --version)
if [[ "$major" =~ ^[0-9]+$ && "$version" != "v${major}."* ]]; then
    printf 'oillamp: expected Node.js %s, got %s\n' "$major" "$version" >&2
    exit 1
fi
rm -rf /var/lib/apt/lists/*
printf '%s\n' "$version"

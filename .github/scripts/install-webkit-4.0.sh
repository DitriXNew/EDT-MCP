#!/usr/bin/env bash
# Installs the webkit2gtk 4.0 library that the form editor of EDT 2026.2 loads (#1668). ubuntu-24.04 ships only 4.1, so
# the library and the three it needs that 24.04 lacks (libjavascriptcoregtk-4.0, libicu70, libsoup2.4) come from the
# ubuntu-22.04 archive. The pin keeps every package 24.04 has at its own version.
set -euo pipefail

sudo tee /etc/apt/sources.list.d/jammy.sources > /dev/null <<'SOURCES'
Types: deb
URIs: http://archive.ubuntu.com/ubuntu
Suites: jammy jammy-updates jammy-security
Components: main
Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg
SOURCES
printf 'Package: *\nPin: release n=jammy*\nPin-Priority: 100\n' | sudo tee /etc/apt/preferences.d/jammy > /dev/null

# Only the added archive: the others were read by the caller.
sudo apt-get update -o Dir::Etc::sourcelist=sources.list.d/jammy.sources -o Dir::Etc::sourceparts=- \
  -o APT::Get::List-Cleanup=0 -o Acquire::Retries=3
sudo apt-get install -y --no-install-recommends -o Acquire::Retries=3 libwebkit2gtk-4.0-37

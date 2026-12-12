#!/usr/bin/env bash
# Verify before execution or extraction. Both EDT setup paths use the same archive.
set -euo pipefail
case "$1" in
    jacoco-cli)
        url=https://repo.maven.apache.org/maven2/org/jacoco/org.jacoco.cli/0.8.16/org.jacoco.cli-0.8.16-nodeps.jar
        file=jacococli.jar
        sha256=1f2a806225623fbd9f53d1ee0e42a6975323de0adebe01c12fc464ed147d756a
        ;;
    eclipse)
        url=$2
        file=eclipse.tar.gz
        # Eclipse Platform 4.38, drops4/R-4.38-202512010920/checksum/
        sha512=e498da6b1203409a9902760d29d6d91f37fa0fa2622cb3b75af517c21ab8dec191439868a4da6a00e6c4829aba9c4f65ef61a6f629dd75e258f609e0de6ead7c
        ;;
    rustup-init)
        url=https://static.rust-lang.org/rustup/archive/1.28.2/x86_64-unknown-linux-gnu/rustup-init
        file=rustup-init
        sha256=20a06e644b0d9bd2fbdbfd52d42540bdde820ea7df86e92e533c073da0cdd43c
        ;;
    *) exit 2 ;;
esac
cd "$RUNNER_TEMP"
curl --disable --proto '=https' --proto-redir '=https' --fail --location --retry 3 --output "$file" -- "$url"
if [[ $1 == eclipse ]]; then
    printf '%s  %s\n' "$sha512" "$file" | sha512sum --check --strict
else
    printf '%s  %s\n' "$sha256" "$file" | sha256sum --check --strict
fi

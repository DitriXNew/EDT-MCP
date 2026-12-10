#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-or-later
set -euo pipefail

check_version() {
    local symbols=$1 prefix=$2 limit=$3 max
    # grep exit 1 means no references to this version family, not a tool error.
    local matches
    if matches=$(grep -oE "${prefix}_[0-9]+(\.[0-9]+)+" <<<"$symbols"); then
        max=$(sort -Vu <<<"$matches" | tail -1)
    else
        local status=$?
        if (( status != 1 )); then return "$status"; fi
        max=''
    fi
    echo "Max $prefix symbol: ${max:-none} (limit $limit)"
    if [[ -n $max && $(printf '%s\n' "$max" "$limit" | sort -V | tail -1) != "$limit" ]]; then
        echo "ABI limit exceeded: $max > $limit" >&2
        return 1
    fi
}

check_symbols() {
    local symbols=$1 status=0
    check_version "$symbols" GLIBC GLIBC_2.28 || status=1
    check_version "$symbols" GLIBCXX GLIBCXX_3.4.25 || status=1
    check_version "$symbols" CXXABI CXXABI_1.3.11 || status=1
    check_version "$symbols" GCC GCC_7.0.0 || status=1
    return "$status"
}

if [[ ${1:-} == --self-test ]]; then
    check_symbols 'GLIBC_2.9 GLIBC_2.28 GLIBCXX_3.4.25 CXXABI_1.3.11 GCC_7.0.0'
    for too_new in GLIBC_2.32 GLIBCXX_3.4.26 CXXABI_1.3.12 GCC_8.0.0; do
        if check_symbols "$too_new"; then
            echo "BUG: gate accepted $too_new" >&2
            exit 1
        fi
    done
    echo 'ABI gate self-test passed (too-new versions rejected)'
    exit 0
fi

if (( $# == 0 )); then
    echo 'Usage: check-linux-abi.sh ELF... | --self-test' >&2
    exit 2
fi
for elf in "$@"; do
    echo "Checking ABI: $elf"
    symbols=$(objdump -T "$elf")
    check_symbols "$symbols"
done

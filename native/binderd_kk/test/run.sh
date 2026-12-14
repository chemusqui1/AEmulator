#!/bin/sh
# Builds binderd_kk for the host with ASan+UBSan and runs the protocol harness, the review-fix cases (extra) and
# the fuzzer, each in both reference modes.
#   sh native/binderd_kk/test/run.sh [output dir]
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=${1:-${TMPDIR:-/tmp}/binderd_kk-test}
mkdir -p "$OUT"
CC=${CC:-gcc}
SAN="-fsanitize=address,undefined -fno-sanitize-recover=undefined -fno-omit-frame-pointer"
$CC -std=gnu11 -O1 -g -Wall -Wextra -Wno-unused-parameter -Werror -DBINDERD_HOST_TEST -DBINDERD_NO_FATAL_HANDLER $SAN \
    -o "$OUT/binderd_host" "$HERE/../binderd_kk.c" -ldl
$CC -std=gnu11 -O1 -g -Wall -Wextra -Wno-unused-parameter -Wno-format-truncation -Werror $SAN -o "$OUT/harness" "$HERE/harness.c"
export ASAN_OPTIONS=${ASAN_OPTIONS:-detect_leaks=1:abort_on_error=0}
export UBSAN_OPTIONS=${UBSAN_OPTIONS:-print_stacktrace=1}
export TMPDIR=${TMPDIR:-/tmp}
"$OUT/harness" "$OUT/binderd_host"
"$OUT/harness" "$OUT/binderd_host" legacy
"$OUT/harness" "$OUT/binderd_host" extra
"$OUT/harness" "$OUT/binderd_host" extra legacy
for seed in 1 2 3 4 5 6 7 8; do
    "$OUT/harness" "$OUT/binderd_host" fuzz $seed 4000
    "$OUT/harness" "$OUT/binderd_host" fuzz $seed 4000 legacy
done
echo "all harness runs passed"

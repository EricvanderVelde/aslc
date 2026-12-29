#!/bin/sh
# Builds generated/debug/service, in which a debugger shows the ASL of the parking example.
set -e
cd "$(dirname "$0")/../.."
out=generated/debug
build/install/aslc/bin/aslc --debug --system parking_system -d $out examples/parking/*/*.slm examples/parking/*.slb
rm -f $out/*.o
printf '%s\n' examples/parking/service.cpp $out/*.cpp | xargs -P 4 -I '{}' sh -c \
    'g++ -std=c++23 -g -Iruntime/include -I'$out' -c "$1" -o '$out'/"$(basename "$1" .cpp)".o' build '{}'
g++ $out/*.o -o $out/service
rm $out/*.o

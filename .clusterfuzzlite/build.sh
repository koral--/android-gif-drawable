#!/bin/bash -eu
# Builds the libFuzzer target of the native decoder, android-gif-drawable/src/fuzz/c/gif_fuzzer.c, with the compiler
# and flags of ClusterFuzzLite. The JNI glue, bitmaps, surfaces and OpenGL are left out, the fuzz target replaces the
# functions of them that the decoder calls.

C=android-gif-drawable/src/main/c
FUZZ=android-gif-drawable/src/fuzz/c
JDK_INCLUDE=$(dirname "$(readlink -f "$(command -v javac)")")/../include

$CC $CFLAGS -std=c11 -D_GNU_SOURCE -include $FUZZ/bionic.h -I"$JDK_INCLUDE" -I"$JDK_INCLUDE/linux" -I$C -I$C/giflib \
	$FUZZ/gif_fuzzer.c \
	$C/control.c $C/decoding.c $C/dispose.c $C/drawing.c $C/gif.c $C/init.c $C/metadata.c $C/time.c \
	$C/giflib/dgif_lib.c $C/giflib/gifalloc.c $C/giflib/openbsd-reallocarray.c \
	$LIB_FUZZING_ENGINE -lpthread -o $OUT/gif_fuzzer

cp $FUZZ/gif_fuzzer.dict $OUT/

# The GIFs of the repository as seeds, after the 3 option bytes of the fuzz target
mkdir -p "$WORK/seeds"
find . -name '*.gif' -size -100k -not -path './.git/*' -print0 | while IFS= read -r -d '' gif; do
	{ printf '\0\0\0'; cat "$gif"; } > "$WORK/seeds/$(basename "$gif")"
done
zip -q -j $OUT/gif_fuzzer_seed_corpus.zip "$WORK"/seeds/*

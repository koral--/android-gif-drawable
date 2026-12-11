/*
 * Force-included by .clusterfuzzlite/build.sh when the decoder is built on Linux: what the headers of bionic provide
 * but those of glibc do not, including headers that bionic includes transitively.
 */
#pragma once

#include <stdint.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <sys/types.h>
#include <sys/stat.h>

#ifndef __unused
#define __unused __attribute__((__unused__))
#endif

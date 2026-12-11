/*
 * libFuzzer target for the native decoder, built by .clusterfuzzlite/build.sh with the jni.h of a JDK, where jobject
 * is a pointer to an opaque struct, so the fake objects are cast.
 *
 * Each input is decoded through every native source (byte array, InputStream with various read sizes, file
 * descriptor at an offset, direct ByteBuffer) with a fake JNIEnv. Besides the errors found by the sanitizers, it
 * aborts when:
 *  - the sources disagree (open error, metadata, error codes, pixels of any frame),
 *  - the second animation loop differs from the first one (decoder out of sync with the frame index),
 *  - seeking to a frame gives other pixels than rendering the frames in order.
 * Optionally, InputStream.reset() starts failing after some calls, as when the app closes the stream. Then only
 * memory safety is checked.
 *
 * Input: 3 option bytes, then the GIF.
 *   byte 0: bits 0-1 sampleSize - 1, bit 2 isOpaque, bits 3-4 extra stride, bits 5-6 stream read sizes (random,
 *           1 byte, as requested), bit 7 failing InputStream.reset()
 *   byte 1: seed of the stream read sizes, and the number of successful resets (modulo 3) with bit 7
 *   byte 2: seed of the seek targets
 */
#include "gif.h"
#include <stdarg.h>
#include <sys/syscall.h>

extern void Java_pl_droidsonroids_gif_GifInfoHandle_setOptions(JNIEnv *, jclass, jlong, jchar, jboolean);
extern jlong Java_pl_droidsonroids_gif_GifInfoHandle_openByteArray(JNIEnv *, jclass, jbyteArray);
extern jlong Java_pl_droidsonroids_gif_GifInfoHandle_openDirectByteBuffer(JNIEnv *, jclass, jobject);
extern jlong Java_pl_droidsonroids_gif_GifInfoHandle_openStream(JNIEnv *, jclass, jobject);
extern jlong Java_pl_droidsonroids_gif_GifInfoHandle_openNativeFileDescriptor(JNIEnv *, jclass, jint, jlong);
extern void Java_pl_droidsonroids_gif_GifInfoHandle_free(JNIEnv *, jclass, jlong);
extern jint Java_pl_droidsonroids_gif_GifInfoHandle_getDuration(JNIEnv *, jclass, jlong);
extern jlong Java_pl_droidsonroids_gif_GifInfoHandle_getAllocationByteCount(JNIEnv *, jclass, jlong);

#define FAIL(...) do { fprintf(stderr, "ORACLE FAILURE: " __VA_ARGS__); fprintf(stderr, "\n"); abort(); } while (0)

/* ---------------- fake JNI ---------------- */

enum { KIND_ARRAY = 1, KIND_STREAM, KIND_DIRECT };

typedef struct {
	int kind;
	uint8_t *data;
	jsize length;
} FakeArray;

typedef struct {
	int kind;
	const uint8_t *data;
	size_t size;
	size_t position;
	size_t mark;
	bool marked;
	uint32_t rng;
	int chunkMode;
} FakeStream;

typedef struct {
	int kind;
	uint8_t *data;
	jlong capacity;
} FakeDirectBuffer;

#define MAX_ARRAYS 16
static FakeArray *arrays[MAX_ARRAYS];
static int arrayCount;
static bool pendingException;
static int resetsLeft = -1; // resets which succeed before they start failing, -1 for never
static char methodIds[4];
#define MID_MARK ((jmethodID) &methodIds[0])
#define MID_READ ((jmethodID) &methodIds[1])
#define MID_RESET ((jmethodID) &methodIds[2])
#define MID_CLOSE ((jmethodID) &methodIds[3])

static void checkNoPendingException(const char *call) {
	if (pendingException) {
		FAIL("JNI %s called with a pending exception", call);
	}
}

static uint32_t nextRandom(uint32_t *state) {
	*state = *state * 1664525u + 1013904223u;
	return *state >> 8;
}

static jint fakeCallIntMethod(JNIEnv *env, jobject obj, jmethodID mid, ...) {
	(void) env;
	checkNoPendingException("CallIntMethod");
	FakeStream *stream = (FakeStream *) obj;
	if (stream->kind != KIND_STREAM || mid != MID_READ) {
		FAIL("unexpected CallIntMethod");
	}
	va_list args;
	va_start(args, mid);
	FakeArray *buffer = (FakeArray *) va_arg(args, jbyteArray);
	const jint offset = va_arg(args, jint);
	const jint length = va_arg(args, jint);
	va_end(args);
	if (buffer->kind != KIND_ARRAY || offset < 0 || length < 0 || (int64_t) offset + length > buffer->length) {
		FAIL("InputStream.read out of bounds: offset %d length %d array %d", offset, length, buffer->length);
	}
	if (length == 0) {
		return 0;
	}
	if (stream->position >= stream->size) {
		return -1;
	}
	size_t count;
	switch (stream->chunkMode) {
		case 1:
			count = 1;
			break;
		case 2:
			count = (size_t) length;
			break;
		default:
			count = 1 + nextRandom(&stream->rng) % (size_t) length;
	}
	if (count > stream->size - stream->position) {
		count = stream->size - stream->position;
	}
	memcpy(buffer->data + offset, stream->data + stream->position, count);
	stream->position += count;
	return (jint) count;
}

static void fakeCallVoidMethod(JNIEnv *env, jobject obj, jmethodID mid, ...) {
	(void) env;
	checkNoPendingException("CallVoidMethod");
	FakeStream *stream = (FakeStream *) obj;
	if (stream->kind != KIND_STREAM) {
		FAIL("unexpected CallVoidMethod");
	}
	if (mid == MID_MARK) {
		stream->mark = stream->position;
		stream->marked = true;
	} else if (mid == MID_RESET) {
		if (resetsLeft == 0) {
			pendingException = true; // IOException, e.g. the stream was closed
			return;
		}
		if (resetsLeft > 0) {
			resetsLeft--;
		}
		if (!stream->marked) {
			pendingException = true; // IOException: Resetting to invalid mark
			return;
		}
		stream->position = stream->mark;
	} else if (mid != MID_CLOSE) {
		FAIL("unexpected CallVoidMethod");
	}
}

static void fakeGetByteArrayRegion(JNIEnv *env, jbyteArray array, jsize start, jsize length, jbyte *buffer) {
	(void) env;
	checkNoPendingException("GetByteArrayRegion");
	FakeArray *fakeArray = (FakeArray *) array;
	if (fakeArray->kind != KIND_ARRAY || start < 0 || length < 0 || (int64_t) start + length > fakeArray->length) {
		FAIL("GetByteArrayRegion out of bounds: start %d length %d array %d", start, length, fakeArray->length);
	}
	memcpy(buffer, fakeArray->data + start, (size_t) length);
}

static FakeArray *newArray(jsize length) {
	if (arrayCount == MAX_ARRAYS) {
		FAIL("too many arrays");
	}
	FakeArray *array = calloc(1, sizeof(FakeArray));
	array->kind = KIND_ARRAY;
	array->data = calloc((size_t) length + 1, 1);
	array->length = length;
	arrays[arrayCount++] = array;
	return array;
}

static void freeArrays(void) {
	int i;
	for (i = 0; i < arrayCount; i++) {
		free(arrays[i]->data);
		free(arrays[i]);
	}
	arrayCount = 0;
}

static jbyteArray fakeNewByteArray(JNIEnv *env, jsize length) {
	(void) env;
	checkNoPendingException("NewByteArray");
	return (jbyteArray) newArray(length);
}

static jsize fakeGetArrayLength(JNIEnv *env, jarray array) {
	(void) env;
	checkNoPendingException("GetArrayLength");
	return ((FakeArray *) array)->length;
}

static jobject fakeNewGlobalRef(JNIEnv *env, jobject obj) {
	(void) env;
	checkNoPendingException("NewGlobalRef");
	return obj;
}

static void fakeDeleteGlobalRef(JNIEnv *env, jobject obj) {
	(void) env;
	(void) obj;
}

static jclass fakeGetObjectClass(JNIEnv *env, jobject obj) {
	(void) env;
	(void) obj;
	checkNoPendingException("GetObjectClass");
	return (jclass) methodIds;
}

static jmethodID fakeGetMethodID(JNIEnv *env, jclass clazz, const char *name, const char *signature) {
	(void) env;
	(void) clazz;
	(void) signature;
	checkNoPendingException("GetMethodID");
	if (strcmp(name, "mark") == 0) return MID_MARK;
	if (strcmp(name, "read") == 0) return MID_READ;
	if (strcmp(name, "reset") == 0) return MID_RESET;
	if (strcmp(name, "close") == 0) return MID_CLOSE;
	FAIL("unexpected method %s", name);
}

static jboolean fakeExceptionCheck(JNIEnv *env) {
	(void) env;
	return pendingException ? JNI_TRUE : JNI_FALSE;
}

static void fakeExceptionClear(JNIEnv *env) {
	(void) env;
	pendingException = false;
}

static void fakeExceptionDescribe(JNIEnv *env) {
	(void) env;
}

static jint fakeMonitorEnter(JNIEnv *env, jobject obj) {
	(void) env;
	(void) obj;
	checkNoPendingException("MonitorEnter");
	return 0;
}

static jint fakeMonitorExit(JNIEnv *env, jobject obj) {
	(void) env;
	(void) obj;
	return 0;
}

static void *fakeGetDirectBufferAddress(JNIEnv *env, jobject buffer) {
	(void) env;
	return ((FakeDirectBuffer *) buffer)->data;
}

static jlong fakeGetDirectBufferCapacity(JNIEnv *env, jobject buffer) {
	(void) env;
	return ((FakeDirectBuffer *) buffer)->capacity;
}

static struct JNINativeInterface_ fakeInterface;
static JNIEnv fakeEnv = &fakeInterface;

JNIEnv *getEnv(void) {
	return &fakeEnv;
}

void DetachCurrentThread(void) {
}

/* ---------------- replacements of exception.c, bitmap.c and jni.c ---------------- */

static int thrownGifError;
static int thrownException;

void throwException(JNIEnv *env, enum Exception exception, char *message) {
	(void) env;
	(void) message;
	if (thrownException == 0 && thrownGifError == 0) {
		thrownException = exception + 1;
	}
}

bool isSourceNull(void *ptr, JNIEnv *env) {
	(void) env;
	return ptr == NULL;
}

void throwGifIOException(int gifErrorCode, JNIEnv *env, bool readErrno) {
	(void) env;
	(void) readErrno;
	if (thrownException == 0 && thrownGifError == 0) {
		thrownGifError = gifErrorCode;
	}
}

int lockPixels(JNIEnv *env, jobject jbitmap, GifInfo *info, void **pixels) {
	(void) env;
	(void) jbitmap;
	(void) info;
	(void) pixels;
	FAIL("lockPixels");
}

void unlockPixels(JNIEnv *env, jobject jbitmap) {
	(void) env;
	(void) jbitmap;
}

static ColorMapObject *defaultCmap;

ColorMapObject *getDefColorMap(void) {
	return defaultCmap;
}

/* ---------------- decoding ---------------- */

#define MAX_FRAMES 256
#define MAX_CANVAS_PIXELS (1 << 20)

enum Source { BYTE_ARRAY, INPUT_STREAM, FILE_DESCRIPTOR, DIRECT_BYTE_BUFFER, SOURCE_COUNT };
static const char *const SOURCE_NAMES[] = {"BYTE_ARRAY", "INPUT_STREAM", "FILE_DESCRIPTOR", "DIRECT_BYTE_BUFFER"};

typedef struct {
	int openGifError;
	int openException;
	uint32_t width, height, frameCount, loopCount;
	int duration;
	uint64_t commentHash;
	int errorAfterOpen;
	bool decoded;
	uint32_t renderedFrames;
	uint64_t frameHashes[2][MAX_FRAMES];
	int errorAfterDecoding;
} Outcome;

static uint64_t hashBytes(const void *data, size_t length) {
	const uint8_t *bytes = data;
	uint64_t hash = 1469598103934665603ULL;
	size_t i = 0;
	for (; i + 8 <= length; i += 8) {
		uint64_t word;
		memcpy(&word, bytes + i, 8);
		hash = (hash ^ word) * 0x100000001b3ULL;
		hash ^= hash >> 29;
	}
	for (; i < length; i++) {
		hash = (hash ^ bytes[i]) * 0x100000001b3ULL;
	}
	return hash;
}

/* With isOpaque only the colours are drawn, the alpha bytes are ignored by the opaque bitmap, so they are not compared */
static uint64_t hashCanvas(const argb *canvas, size_t pixelCount, bool isOpaque) {
	if (!isOpaque) {
		return hashBytes(canvas, pixelCount * sizeof(argb));
	}
	argb *copy = malloc(pixelCount * sizeof(argb));
	if (copy == NULL) {
		abort();
	}
	size_t i;
	for (i = 0; i < pixelCount; i++) {
		copy[i] = canvas[i];
		copy[i].alpha = 0xFF;
	}
	const uint64_t hash = hashBytes(copy, pixelCount * sizeof(argb));
	free(copy);
	return hash;
}

static GifInfo *openSource(enum Source source, const uint8_t *gif, size_t size, uint32_t streamSeed, int chunkMode,
                           FakeStream *stream, FakeDirectBuffer *directBuffer) {
	jlong handle = 0;
	switch (source) {
		case BYTE_ARRAY: {
			FakeArray *array = newArray((jsize) size);
			memcpy(array->data, gif, size);
			handle = Java_pl_droidsonroids_gif_GifInfoHandle_openByteArray(&fakeEnv, NULL, (jbyteArray) array);
			break;
		}
		case INPUT_STREAM:
			*stream = (FakeStream) {.kind = KIND_STREAM, .data = gif, .size = size, .rng = streamSeed, .chunkMode = chunkMode};
			handle = Java_pl_droidsonroids_gif_GifInfoHandle_openStream(&fakeEnv, NULL, (jobject) stream);
			break;
		case FILE_DESCRIPTOR: {
			// Like an asset in an APK, the GIF does not start at the beginning of the file. The decoder closes the
			// descriptor.
			const int fd = (int) syscall(__NR_memfd_create, "gif", 0);
			if (fd < 0) {
				FAIL("memfd_create");
			}
			static const uint8_t prefix[7] = {1, 2, 3, 4, 5, 6, 7};
			if (write(fd, prefix, sizeof(prefix)) != sizeof(prefix) || (size > 0 && write(fd, gif, size) != (ssize_t) size)) {
				FAIL("write");
			}
			handle = Java_pl_droidsonroids_gif_GifInfoHandle_openNativeFileDescriptor(&fakeEnv, NULL, fd, sizeof(prefix));
			break;
		}
		case DIRECT_BYTE_BUFFER:
			if (size == 0) {
				return NULL; // rejected in Java
			}
			*directBuffer = (FakeDirectBuffer) {.kind = KIND_DIRECT, .data = malloc(size), .capacity = (jlong) size};
			memcpy(directBuffer->data, gif, size);
			handle = Java_pl_droidsonroids_gif_GifInfoHandle_openDirectByteBuffer(&fakeEnv, NULL, (jobject) directBuffer);
			break;
		default:
			FAIL("source");
	}
	if (pendingException) {
		FAIL("%s: exception left pending after open", SOURCE_NAMES[source]);
	}
	return (GifInfo *) (intptr_t) handle;
}

static void renderFrame(GifInfo *info, argb *canvas) {
	// Like Java_pl_droidsonroids_gif_GifInfoHandle_renderFrame
	DDGifSlurp(info, true, false);
	if (info->currentIndex == 0) {
		prepareCanvas(canvas, info);
	}
	getBitmap(canvas, info);
}

static void decode(enum Source source, const uint8_t *gif, size_t size, uint8_t options, uint8_t streamSeed,
                   uint8_t seekSeed, Outcome *outcome) {
	memset(outcome, 0, sizeof(*outcome));
	thrownGifError = 0;
	thrownException = 0;
	FakeStream stream;
	FakeDirectBuffer directBuffer = {0};
	const int chunkMode = (options >> 5) & 3;
	GifInfo *info = openSource(source, gif, size, streamSeed * 2654435761u + 1, chunkMode, &stream, &directBuffer);
	if (info == NULL) {
		outcome->openGifError = source == DIRECT_BYTE_BUFFER && size == 0 ? D_GIF_ERR_READ_FAILED : thrownGifError;
		outcome->openException = thrownException;
		if (outcome->openGifError == 0 && outcome->openException == 0) {
			FAIL("%s: open failed without an exception", SOURCE_NAMES[source]);
		}
		free(directBuffer.data);
		return;
	}
	if (thrownGifError != 0 || thrownException != 0) {
		FAIL("%s: exception thrown but a handle returned", SOURCE_NAMES[source]);
	}
	GifFileType *const gifFile = info->gifFilePtr;
	outcome->width = (uint32_t) gifFile->SWidth;
	outcome->height = (uint32_t) gifFile->SHeight;
	outcome->frameCount = (uint32_t) gifFile->ImageCount;
	outcome->loopCount = (uint32_t) info->loopCount;
	outcome->duration = Java_pl_droidsonroids_gif_GifInfoHandle_getDuration(&fakeEnv, NULL, (jlong) (intptr_t) info);
	outcome->commentHash = info->comment != NULL ? hashBytes(info->comment, strlen(info->comment)) : 0;
	outcome->errorAfterOpen = gifFile->Error;

	const uint_fast16_t sampleSize = (uint_fast16_t) ((options & 3) + 1);
	Java_pl_droidsonroids_gif_GifInfoHandle_setOptions(&fakeEnv, NULL, (jlong) (intptr_t) info, (jchar) sampleSize, (options & 4) != 0);
	const uint32_t width = (uint32_t) gifFile->SWidth;
	const uint32_t height = (uint32_t) gifFile->SHeight;
	const uint32_t stride = width + ((options >> 3) & 3);
	if ((uint64_t) stride * height <= MAX_CANVAS_PIXELS) {
		outcome->decoded = true;
		argb *canvas = calloc((size_t) stride * height, sizeof(argb));
		info->stride = stride;
		info->loopCount = 0; // loop forever, to compare loops
		const uint32_t frames = outcome->frameCount < MAX_FRAMES ? outcome->frameCount : MAX_FRAMES;
		const int loops = outcome->frameCount <= MAX_FRAMES ? 2 : 1;
		int loop;
		uint32_t i;
		for (loop = 0; loop < loops; loop++) {
			for (i = 0; i < frames; i++) {
				if ((uint32_t) info->currentIndex != i) {
					FAIL("%s: current index %u instead of %u", SOURCE_NAMES[source], (unsigned) info->currentIndex, i);
				}
				renderFrame(info, canvas);
				outcome->frameHashes[loop][i] = hashCanvas(canvas, (size_t) stride * height, info->isOpaque);
				outcome->renderedFrames++;
			}
		}
		if (loops == 2) {
			for (i = 0; i < frames; i++) {
				if (outcome->frameHashes[0][i] != outcome->frameHashes[1][i]) {
					FAIL("%s: frame %u differs in the second loop", SOURCE_NAMES[source], i);
				}
			}
		}
		Java_pl_droidsonroids_gif_GifInfoHandle_getAllocationByteCount(&fakeEnv, NULL, (jlong) (intptr_t) info);
		if (loops == 2 && frames > 0) {
			// Like GifDrawable.seekToFrame, starting from where rendering stopped
			uint32_t seekState = seekSeed + 1u;
			int k;
			for (k = 0; k < 4; k++) {
				const uint32_t target = nextRandom(&seekState) % frames;
				seek(info, target, canvas);
				const uint64_t hash = hashCanvas(canvas, (size_t) stride * height, info->isOpaque);
				if (hash != outcome->frameHashes[0][target]) {
					FAIL("%s: seeking to frame %u gives other pixels than rendering it", SOURCE_NAMES[source], target);
				}
			}
		}
		free(canvas);
	}
	outcome->errorAfterDecoding = gifFile->Error;
	Java_pl_droidsonroids_gif_GifInfoHandle_free(&fakeEnv, NULL, (jlong) (intptr_t) info);
	free(directBuffer.data);
	if (pendingException) {
		FAIL("%s: exception left pending", SOURCE_NAMES[source]);
	}
}

static void compare(const Outcome *expected, const Outcome *actual, enum Source source) {
#define SAME(field) if (expected->field != actual->field) FAIL("%s: " #field " %lld instead of %lld", SOURCE_NAMES[source], (long long) actual->field, (long long) expected->field)
	SAME(openGifError);
	SAME(openException);
	SAME(width);
	SAME(height);
	SAME(frameCount);
	SAME(loopCount);
	SAME(duration);
	SAME(commentHash);
	SAME(errorAfterOpen);
	SAME(decoded);
	SAME(renderedFrames);
	SAME(errorAfterDecoding);
	uint32_t i;
	const uint32_t frames = expected->frameCount < MAX_FRAMES ? expected->frameCount : MAX_FRAMES;
	if (expected->decoded) {
		for (i = 0; i < frames; i++) {
			if (expected->frameHashes[0][i] != actual->frameHashes[0][i]) {
				FAIL("%s: frame %u differs from BYTE_ARRAY", SOURCE_NAMES[source], i);
			}
		}
	}
#undef SAME
}

/*
 * The stream cannot be rewound after some loops, e.g. because the app closed it. The animation is rendered over the
 * end of the loops, which used to read past the frames. Only memory safety is checked.
 */
static void renderWithFailingReset(const uint8_t *gif, size_t size, int successfulResets) {
	FakeStream stream;
	FakeDirectBuffer directBuffer = {0};
	thrownGifError = 0;
	thrownException = 0;
	resetsLeft = successfulResets;
	GifInfo *info = openSource(INPUT_STREAM, gif, size, 1, 2, &stream, &directBuffer);
	if (info != NULL) {
		GifFileType *const gifFile = info->gifFilePtr;
		const uint32_t width = (uint32_t) gifFile->SWidth;
		const uint32_t height = (uint32_t) gifFile->SHeight;
		if ((uint64_t) width * height <= MAX_CANVAS_PIXELS && gifFile->ImageCount <= MAX_FRAMES) {
			argb *canvas = calloc((size_t) width * height, sizeof(argb));
			info->stride = width;
			info->loopCount = 0;
			uint32_t n;
			for (n = 0; n < (uint32_t) gifFile->ImageCount * 2 + 2; n++) {
				renderFrame(info, canvas);
			}
			free(canvas);
		}
		Java_pl_droidsonroids_gif_GifInfoHandle_free(&fakeEnv, NULL, (jlong) (intptr_t) info);
	}
	resetsLeft = -1;
	pendingException = false;
}

static void initialize(void) {
	fakeInterface.CallIntMethod = fakeCallIntMethod;
	fakeInterface.CallVoidMethod = fakeCallVoidMethod;
	fakeInterface.GetByteArrayRegion = fakeGetByteArrayRegion;
	fakeInterface.NewByteArray = fakeNewByteArray;
	fakeInterface.GetArrayLength = fakeGetArrayLength;
	fakeInterface.NewGlobalRef = fakeNewGlobalRef;
	fakeInterface.DeleteGlobalRef = fakeDeleteGlobalRef;
	fakeInterface.GetObjectClass = fakeGetObjectClass;
	fakeInterface.GetMethodID = fakeGetMethodID;
	fakeInterface.ExceptionCheck = fakeExceptionCheck;
	fakeInterface.ExceptionClear = fakeExceptionClear;
	fakeInterface.ExceptionDescribe = fakeExceptionDescribe;
	fakeInterface.MonitorEnter = fakeMonitorEnter;
	fakeInterface.MonitorExit = fakeMonitorExit;
	fakeInterface.GetDirectBufferAddress = fakeGetDirectBufferAddress;
	fakeInterface.GetDirectBufferCapacity = fakeGetDirectBufferCapacity;
	// Like JNI_OnLoad
	defaultCmap = GifMakeMapObject(8, NULL);
	uint_fast16_t color;
	for (color = 1; color < 256; color++) {
		defaultCmap->Colors[color].Red = (GifByteType) color;
		defaultCmap->Colors[color].Green = (GifByteType) color;
		defaultCmap->Colors[color].Blue = (GifByteType) color;
	}
}

static Outcome outcomes[SOURCE_COUNT];

int LLVMFuzzerTestOneInput(const uint8_t *data, size_t size) {
	static bool initialized;
	if (!initialized) {
		initialize();
		initialized = true;
	}
	if (size < 3) {
		return 0;
	}
	const uint8_t options = data[0];
	const uint8_t streamSeed = data[1];
	const uint8_t seekSeed = data[2];
	if ((options & 0x80) != 0) {
		renderWithFailingReset(data + 3, size - 3, streamSeed % 3);
		freeArrays();
		return 0;
	}
	int source;
	for (source = 0; source < SOURCE_COUNT; source++) {
		decode((enum Source) source, data + 3, size - 3, options, streamSeed, seekSeed, &outcomes[source]);
		freeArrays();
		if (source > 0) {
			compare(&outcomes[0], &outcomes[source], (enum Source) source);
		}
	}
	return 0;
}

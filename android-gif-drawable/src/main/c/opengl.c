#include "gif.h"
#include <GLES2/gl2.h>

typedef struct {
	struct pollfd eventPollFd;
	/**
	 * The last complete frame, read by the GL upload calls. Guarded by renderMutex.
	 */
	void *frameBuffer;
	/**
	 * The frame being composed by the decoder thread or a seek. Guarded by decodeMutex, like the decoder state in GifInfo.
	 */
	void *canvas;
	pthread_mutex_t renderMutex;
	pthread_mutex_t decodeMutex;
	/**
	 * Number of seeks waiting for decodeMutex, they go before the next frame of the decoder thread.
	 */
	uint32_t waitingSeeks;
	/**
	 * Signalled when a seek is done, the decoder thread waits on it with decodeMutex while seeks are waiting.
	 */
	pthread_cond_t seekCond;
	pthread_t slurpThread;
} TexImageDescriptor;

__unused JNIEXPORT void JNICALL
Java_pl_droidsonroids_gif_GifInfoHandle_glTexImage2D(JNIEnv *__unused unused, jclass __unused handleClass, jlong gifInfo, jint target, jint level) {
	GifInfo *info = (GifInfo *) (intptr_t) gifInfo;
	if (info == NULL || info->frameBufferDescriptor == NULL) {
		return;
	}
	const GLsizei width = (const GLsizei) info->gifFilePtr->SWidth;
	const GLsizei height = (const GLsizei) info->gifFilePtr->SHeight;
	TexImageDescriptor *descriptor = info->frameBufferDescriptor;
	void *const pixels = descriptor->frameBuffer;
	pthread_mutex_lock(&descriptor->renderMutex);
	glTexImage2D((GLenum) target, level, GL_RGBA, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
	pthread_mutex_unlock(&descriptor->renderMutex);
}

__unused JNIEXPORT void JNICALL
Java_pl_droidsonroids_gif_GifInfoHandle_glTexSubImage2D(JNIEnv *__unused env, jclass __unused handleClass, jlong gifInfo, jint target, jint level) {
	GifInfo *info = (GifInfo *) (intptr_t) gifInfo;
	if (info == NULL || info->frameBufferDescriptor == NULL) {
		return;
	}
	const GLsizei width = (const GLsizei) info->gifFilePtr->SWidth;
	const GLsizei height = (const GLsizei) info->gifFilePtr->SHeight;
	TexImageDescriptor *descriptor = info->frameBufferDescriptor;
	void *const pixels = descriptor->frameBuffer;
	pthread_mutex_lock(&descriptor->renderMutex);
	glTexSubImage2D((GLenum) target, level, 0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
	pthread_mutex_unlock(&descriptor->renderMutex);
}

/**
 * Copies the composed frame to the frame buffer read by the GL upload calls. Must be called with decodeMutex held.
 */
static void publishFrame(TexImageDescriptor *texImageDescriptor, const GifInfo *info) {
	pthread_mutex_lock(&texImageDescriptor->renderMutex);
	memcpy(texImageDescriptor->frameBuffer, texImageDescriptor->canvas, (size_t) info->stride * info->gifFilePtr->SHeight * sizeof(argb));
	pthread_mutex_unlock(&texImageDescriptor->renderMutex);
}

static void *slurp(void *pVoidInfo) {
	GifInfo *info = pVoidInfo;
	TexImageDescriptor *texImageDescriptor = info->frameBufferDescriptor;
	JNIEnv *env = getEnv();
	while (true) {
		pthread_mutex_lock(&texImageDescriptor->decodeMutex);
		// otherwise a seek could wait long for the mutex if the frames are decoded back to back
		while (__atomic_load_n(&texImageDescriptor->waitingSeeks, __ATOMIC_SEQ_CST) > 0) {
			pthread_cond_wait(&texImageDescriptor->seekCond, &texImageDescriptor->decodeMutex);
		}
		long long invalidationDelayMillis = -1;
		// Once the animation is completed the last frame stays as it is, until the thread is stopped
		if (!isAnimationCompleted(info)) {
			const long renderStartTime = getRealTime();
			DDGifSlurp(info, true, false);
			if (info->currentIndex == 0) {
				prepareCanvas(texImageDescriptor->canvas, info);
			}
			const uint_fast32_t frameDuration = getBitmap(texImageDescriptor->canvas, info);
			publishFrame(texImageDescriptor, info);
			invalidationDelayMillis = calculateInvalidationDelay(info, renderStartTime, frameDuration);
		}
		pthread_mutex_unlock(&texImageDescriptor->decodeMutex);

		const int pollResult = TEMP_FAILURE_RETRY(poll(&texImageDescriptor->eventPollFd, 1, (int) invalidationDelayMillis));
		if (pollResult < 0) {
			throwException(env, RUNTIME_EXCEPTION_ERRNO, "Could not poll on eventfd ");
			break;
		} else if (pollResult > 0) {
			break;
		}
	}
	DetachCurrentThread();
	return NULL;
}

static void stopDecoderThread(JNIEnv *env, TexImageDescriptor *texImageDescriptor) {
	if (texImageDescriptor->eventPollFd.fd == -1) {
		return;
	}
	// closing the descriptor would not wake up poll() waiting on it
	const uint64_t stopRequest = 1;
	if (write(texImageDescriptor->eventPollFd.fd, &stopRequest, sizeof(stopRequest)) != sizeof(stopRequest)) {
		throwException(env, RUNTIME_EXCEPTION_ERRNO, "Eventfd write failed ");
	}
	errno = pthread_join(texImageDescriptor->slurpThread, NULL);
	THROW_ON_NONZERO_RESULT(errno, "Slurp thread join failed ");
	if (close(texImageDescriptor->eventPollFd.fd) != 0 && errno != EINTR) {
		throwException(env, RUNTIME_EXCEPTION_ERRNO, "Eventfd close failed ");
	}

	texImageDescriptor->eventPollFd.fd = -1;
}

static void releaseTexImageDescriptor(GifInfo *info, JNIEnv *env) {
	TexImageDescriptor *descriptor = info->frameBufferDescriptor;
	stopDecoderThread(env, descriptor);
	info->frameBufferDescriptor = NULL;
	free(descriptor->frameBuffer);
	free(descriptor->canvas);
	errno = pthread_mutex_destroy(&descriptor->renderMutex);
	THROW_ON_NONZERO_RESULT(errno, "Render mutex destroy failed ");
	errno = pthread_mutex_destroy(&descriptor->decodeMutex);
	THROW_ON_NONZERO_RESULT(errno, "Decode mutex destroy failed ");
	errno = pthread_cond_destroy(&descriptor->seekCond);
	THROW_ON_NONZERO_RESULT(errno, "Seek condition destroy failed ");
	free(descriptor);
}

__unused JNIEXPORT void JNICALL
Java_pl_droidsonroids_gif_GifInfoHandle_initTexImageDescriptor(JNIEnv *env, jclass __unused handleClass, jlong gifInfo) {
	GifInfo *info = (GifInfo *) (intptr_t) gifInfo;
	if (info == NULL) {
		return;
	}
	TexImageDescriptor *descriptor = malloc(sizeof(TexImageDescriptor));
	if (!descriptor) {
		throwException(env, OUT_OF_MEMORY_ERROR, OOME_MESSAGE);
		return;
	}
	descriptor->eventPollFd.fd = -1;
	const GifWord width = info->gifFilePtr->SWidth;
	const GifWord height = info->gifFilePtr->SHeight;
	descriptor->frameBuffer = calloc((size_t) width * height, sizeof(argb));
	descriptor->canvas = calloc((size_t) width * height, sizeof(argb));
	if (!descriptor->frameBuffer || !descriptor->canvas) {
		free(descriptor->frameBuffer);
		free(descriptor->canvas);
		free(descriptor);
		throwException(env, OUT_OF_MEMORY_ERROR, OOME_MESSAGE);
		return;
	}
	descriptor->waitingSeeks = 0;
	int initErrno = pthread_mutex_init(&descriptor->renderMutex, NULL);
	if (initErrno == 0) {
		initErrno = pthread_mutex_init(&descriptor->decodeMutex, NULL);
		if (initErrno == 0) {
			initErrno = pthread_cond_init(&descriptor->seekCond, NULL);
			if (initErrno != 0) {
				pthread_mutex_destroy(&descriptor->decodeMutex);
			}
		}
		if (initErrno != 0) {
			pthread_mutex_destroy(&descriptor->renderMutex);
		}
	}
	if (initErrno != 0) {
		free(descriptor->frameBuffer);
		free(descriptor->canvas);
		free(descriptor);
		errno = initErrno;
		throwException(env, RUNTIME_EXCEPTION_ERRNO, "Mutex initialization failed ");
		return;
	}
	info->stride = (uint32_t) width;
	info->frameBufferDescriptor = descriptor;
	info->destructor = releaseTexImageDescriptor;
}

__unused JNIEXPORT void JNICALL
Java_pl_droidsonroids_gif_GifInfoHandle_startDecoderThread(JNIEnv *env, jclass __unused handleClass, jlong gifInfo) {
	GifInfo *info = (GifInfo *) (intptr_t) gifInfo;
	if (info == NULL) {
		return;
	}
	TexImageDescriptor *texImageDescriptor = info->frameBufferDescriptor;
	if (texImageDescriptor == NULL || texImageDescriptor->eventPollFd.fd != -1) {
		return;
	}

	texImageDescriptor->eventPollFd.events = POLL_IN;
	texImageDescriptor->eventPollFd.fd = eventfd(0, 0);
	if (texImageDescriptor->eventPollFd.fd == -1) {
		throwException(env, RUNTIME_EXCEPTION_ERRNO, "Eventfd creation failed ");
		return;
	}

	errno = pthread_create(&texImageDescriptor->slurpThread, NULL, slurp, info);
	if (errno != 0) {
		const int createErrno = errno;
		close(texImageDescriptor->eventPollFd.fd);
		texImageDescriptor->eventPollFd.fd = -1;
		errno = createErrno;
		throwException(env, RUNTIME_EXCEPTION_ERRNO, "Slurp thread creation failed ");
	}
}

__unused JNIEXPORT void JNICALL
Java_pl_droidsonroids_gif_GifInfoHandle_stopDecoderThread(JNIEnv *env, jclass __unused handleClass, jlong gifInfo) {
	GifInfo *info = (GifInfo *) (intptr_t) gifInfo;
	if (info == NULL || info->frameBufferDescriptor == NULL) {
		return;
	}
	stopDecoderThread(env, info->frameBufferDescriptor);
}

__unused JNIEXPORT void JNICALL
Java_pl_droidsonroids_gif_GifInfoHandle_seekToFrameGL(__unused JNIEnv *env, jclass __unused handleClass, jlong gifInfo, jint desiredIndex) {
	GifInfo *info = (GifInfo *) (intptr_t) gifInfo;
	if (info == NULL) {
		return;
	}
	TexImageDescriptor *descriptor = info->frameBufferDescriptor;
	if (descriptor == NULL) {
		return;
	}
	// the decoder thread may be running, it uses the same decoder state
	__atomic_add_fetch(&descriptor->waitingSeeks, 1, __ATOMIC_SEQ_CST);
	pthread_mutex_lock(&descriptor->decodeMutex);
	__atomic_sub_fetch(&descriptor->waitingSeeks, 1, __ATOMIC_SEQ_CST);
	seek(info, (uint_fast32_t) desiredIndex, descriptor->canvas);
	publishFrame(descriptor, info);
	pthread_cond_signal(&descriptor->seekCond);
	pthread_mutex_unlock(&descriptor->decodeMutex);
}


package pl.droidsonroids.gif;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.SystemClock;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicReference;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import pl.droidsonroids.gif.test.R;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class GifTexImage2DTest {

	private static final long STRESS_MILLIS = 2500;

	@Test
	public void uploadsSeekedFrames() throws Exception {
		final byte[] gif = readRawResource(R.raw.test);
		final DecodedGif decoded = DecodedGif.decode(gif);
		final GifTexImage2D texImage = new GifTexImage2D(new InputSource.ByteArraySource(gif), null);
		final OffscreenGl gl = new OffscreenGl(decoded.width, decoded.height);
		try {
			for (int frame = decoded.numberOfFrames - 1; frame >= 0; frame--) {
				texImage.seekToFrame(frame);
				assertEquals("frame " + frame, decoded.frameChecksums[frame], gl.uploadAndChecksum(texImage));
			}
		} finally {
			gl.release();
			texImage.recycle();
		}
	}

	/**
	 * Seeks from two threads and uploads the frame from a third one while the decoder thread renders frames back to back.
	 * All of them used to decode with the same decoder state at once, which crashed with a use-after-free of the raster.
	 * The seekers pause after each seek, otherwise the decoder thread, which lets waiting seeks go first, would hardly run.
	 */
	@Test(timeout = 30000)
	public void seekingWhileDecoderThreadRuns() throws Exception {
		final byte[] gif = readRawResource(R.raw.test);
		final DecodedGif decoded = DecodedGif.decode(gif);
		final GifTexImage2D texImage = new GifTexImage2D(new InputSource.ByteArraySource(gif), null);
		final OffscreenGl gl = new OffscreenGl(decoded.width, decoded.height);
		try {
			texImage.setSpeed(1000f);
			texImage.startDecoderThread();
			final long end = SystemClock.uptimeMillis() + STRESS_MILLIS;
			final AtomicReference<Throwable> failure = new AtomicReference<>();
			final Thread[] seekers = new Thread[2];
			for (int i = 0; i < seekers.length; i++) {
				final int step = i + 1;
				seekers[i] = new Thread(new Runnable() {
					@Override
					public void run() {
						try {
							for (int frame = 0; SystemClock.uptimeMillis() < end; frame = (frame + step) % decoded.numberOfFrames) {
								texImage.seekToFrame(frame);
								Thread.sleep(0, 500000);
							}
						} catch (Throwable t) {
							failure.compareAndSet(null, t);
						}
					}
				});
				seekers[i].start();
			}
			while (SystemClock.uptimeMillis() < end) {
				gl.uploadAndChecksum(texImage);
			}
			for (final Thread seeker : seekers) {
				seeker.join();
			}
			texImage.stopDecoderThread();
			assertNull(failure.get());

			for (int frame = decoded.numberOfFrames - 1; frame >= 0; frame--) {
				texImage.seekToFrame(frame);
				assertEquals("frame " + frame, decoded.frameChecksums[frame], gl.uploadAndChecksum(texImage));
			}
		} finally {
			gl.release();
			texImage.recycle();
		}
	}

	/**
	 * Once a finite animation is completed the decoder thread waits without a timeout, closing its eventfd did not wake it up.
	 */
	@Test(timeout = 10000)
	public void stopDecoderThreadAfterAnimationCompleted() throws Exception {
		final byte[] gif = GifBuilder.gif(1, 1, new int[]{DecodedGif.RED, DecodedGif.GREEN})
				.netscapeLoop(1)
				.graphicControl(GifBuilder.DISPOSAL_NONE, 2, GifBuilder.NO_TRANSPARENCY)
				.image(0, 0, 1, 1, 0)
				.graphicControl(GifBuilder.DISPOSAL_NONE, 2, GifBuilder.NO_TRANSPARENCY)
				.image(0, 0, 1, 1, 1)
				.trailer()
				.build();
		final GifTexImage2D texImage = new GifTexImage2D(new InputSource.ByteArraySource(gif), null);
		texImage.startDecoderThread();
		Thread.sleep(500);
		texImage.stopDecoderThread();
		texImage.recycle();
	}

	private static final class OffscreenGl {
		private final int width;
		private final int height;
		private final EGLDisplay display;
		private final EGLContext context;
		private final EGLSurface surface;
		private final ByteBuffer pixels;
		private final Bitmap bitmap;

		OffscreenGl(final int width, final int height) {
			this.width = width;
			this.height = height;
			display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
			final int[] version = new int[2];
			assertTrue(EGL14.eglInitialize(display, version, 0, version, 1));
			final EGLConfig[] configs = new EGLConfig[1];
			final int[] numConfigs = new int[1];
			final int[] configAttributes = {
					EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
					EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
					EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
					EGL14.EGL_NONE
			};
			assertTrue(EGL14.eglChooseConfig(display, configAttributes, 0, configs, 0, 1, numConfigs, 0));
			assertTrue(numConfigs[0] > 0);
			context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
					new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
			assertTrue(context != EGL14.EGL_NO_CONTEXT);
			surface = EGL14.eglCreatePbufferSurface(display, configs[0], new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
			assertTrue(surface != EGL14.EGL_NO_SURFACE);
			assertTrue(EGL14.eglMakeCurrent(display, surface, surface, context));

			final int[] names = new int[1];
			GLES20.glGenTextures(1, names, 0);
			final int texture = names[0];
			GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
			GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
			GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
			GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
			GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
			GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
			GLES20.glGenFramebuffers(1, names, 0);
			GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, names[0]);
			GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, texture, 0);
			assertEquals(GLES20.GL_FRAMEBUFFER_COMPLETE, GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER));
			pixels = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder());
			bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
		}

		/**
		 * Uploads the current frame with {@link GifTexImage2D#glTexSubImage2D(int, int)} and reads it back.
		 */
		long uploadAndChecksum(final GifTexImage2D texImage) {
			texImage.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0);
			pixels.rewind();
			GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels);
			assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError());
			pixels.rewind();
			bitmap.copyPixelsFromBuffer(pixels);
			return DecodedGif.checksum(bitmap);
		}

		void release() {
			EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
			EGL14.eglDestroySurface(display, surface);
			EGL14.eglDestroyContext(display, context);
			EGL14.eglTerminate(display);
			bitmap.recycle();
		}
	}

	private static byte[] readRawResource(final int id) throws IOException {
		final Resources resources = InstrumentationRegistry.getInstrumentation().getContext().getResources();
		final InputStream stream = resources.openRawResource(id);
		try {
			final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			final byte[] buffer = new byte[8192];
			int read;
			while ((read = stream.read(buffer)) != -1) {
				bytes.write(buffer, 0, read);
			}
			return bytes.toByteArray();
		} finally {
			stream.close();
		}
	}
}

package pl.droidsonroids.gif;

import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.Debug;
import android.os.Handler;
import android.os.HandlerThread;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static pl.droidsonroids.gif.DecodedGif.palette;
import static pl.droidsonroids.gif.GifBuilder.gif;

/**
 * Rendering to a {@link android.view.Surface}, like {@link GifTextureView} does.
 */
@RunWith(AndroidJUnit4.class)
public class SurfaceBindingTest {

	private static final int SIZE = 1500;
	// RGBA bytes read as a big-endian int
	private static final int OPAQUE_RED = 0xFF0000FF;

	private HandlerThread imageThread;
	private ImageReader imageReader;
	private GifInfoHandle handle;

	@Before
	public void setUp() throws Exception {
		imageThread = new HandlerThread("images");
		imageThread.start();
		imageReader = ImageReader.newInstance(SIZE, SIZE, PixelFormat.RGBA_8888, 2);
		handle = new GifInfoHandle(gif(SIZE, SIZE, palette("RGBW")).image(0, 0, SIZE, SIZE, 0).trailer().build());
	}

	@After
	public void tearDown() throws InterruptedException {
		handle.recycle();
		// The listener reads images on the image thread, so the reader is closed only once that thread has ended
		imageThread.quitSafely();
		imageThread.join();
		imageReader.close();
	}

	/**
	 * A copy of the frame used to be kept after unbinding, never to be used.
	 */
	@Test
	public void unbindingDoesNotKeepCopyOfFrame() throws Exception {
		final CountDownLatch frameRendered = new CountDownLatch(1);
		imageReader.setOnImageAvailableListener(reader -> {
			final Image image = reader.acquireLatestImage();
			if (image == null) {
				return;
			}
			final Image.Plane plane = image.getPlanes()[0];
			final ByteBuffer pixels = plane.getBuffer();
			// The rows may be padded, so the last pixel is not at the end of the buffer
			final int lastPixelOffset = (image.getHeight() - 1) * plane.getRowStride() + (image.getWidth() - 1) * plane.getPixelStride();
			if (pixels.getInt(0) == OPAQUE_RED && pixels.getInt(lastPixelOffset) == OPAQUE_RED) {
				frameRendered.countDown();
			}
			image.close();
		}, new Handler(imageThread.getLooper()));
		final Thread renderThread = new Thread(() -> handle.bindSurface(imageReader.getSurface(), null));
		renderThread.start();
		assertTrue("frame not rendered", frameRendered.await(10, TimeUnit.SECONDS));

		final long allocatedBeforeUnbinding = Debug.getNativeHeapAllocatedSize();
		handle.postUnbindSurface();
		renderThread.join(10000);
		assertFalse(renderThread.isAlive());

		final long allocatedByUnbinding = Debug.getNativeHeapAllocatedSize() - allocatedBeforeUnbinding;
		final long frameSize = (long) SIZE * SIZE * 4;
		assertTrue("allocated " + allocatedByUnbinding + " bytes", allocatedByUnbinding < frameSize / 2);
	}
}

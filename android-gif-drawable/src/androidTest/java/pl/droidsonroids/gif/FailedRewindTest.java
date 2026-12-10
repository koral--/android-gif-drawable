package pl.droidsonroids.gif;

import android.graphics.Bitmap;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static pl.droidsonroids.gif.DecodedGif.palette;
import static pl.droidsonroids.gif.GifBuilder.DISPOSAL_BACKGROUND;
import static pl.droidsonroids.gif.GifBuilder.DISPOSAL_NONE;
import static pl.droidsonroids.gif.GifBuilder.NO_TRANSPARENCY;
import static pl.droidsonroids.gif.GifBuilder.gif;

/**
 * Rewinding the input after the last frame fails, e.g. when the app closed the stream.
 */
@RunWith(AndroidJUnit4.class)
public class FailedRewindTest {

	@Test
	public void frameIndexStaysInRangeWhenRewindFails() throws Exception {
		// The first frame is disposed to background, so drawing the last one again without its pixels would show
		final byte[] bytes = gif(2, 1, palette("RGBW"))
				.netscapeLoop(0)
				.graphicControl(DISPOSAL_BACKGROUND, 10, NO_TRANSPARENCY)
				.image(0, 0, 2, 1, 0)
				.graphicControl(DISPOSAL_NONE, 10, NO_TRANSPARENCY)
				.image(1, 0, 1, 1, 1)
				.trailer()
				.build();
		final ResetFailingStream stream = new ResetFailingStream(bytes);
		final GifInfoHandle handle = new GifInfoHandle(stream);
		final Bitmap bitmap = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888);
		try {
			assertEquals("rewinds after the initial pass", 1, stream.resetCount);
			final int frameCount = handle.getNumberOfFrames();
			int renderedFrames = 0;
			while (handle.renderFrame(bitmap) >= 0) {
				assertTrue("animation ended", ++renderedFrames <= frameCount);
			}
			assertEquals(2, stream.resetCount);
			assertTrue("index " + handle.getCurrentFrameIndex() + " of " + frameCount, handle.getCurrentFrameIndex() < frameCount);
			// what GifDrawable.start() does after the animation ended
			for (int i = 0; i < 2; i++) {
				handle.renderFrame(bitmap);
				assertTrue("index " + handle.getCurrentFrameIndex() + " of " + frameCount, handle.getCurrentFrameIndex() < frameCount);
			}
			assertEquals(".G", DecodedGif.render(bitmap));
		} finally {
			handle.recycle();
			bitmap.recycle();
		}
	}

	private static final class ResetFailingStream extends BufferedInputStream {
		int resetCount;

		ResetFailingStream(final byte[] bytes) {
			super(new ByteArrayInputStream(bytes));
		}

		@Override
		public synchronized void reset() throws IOException {
			if (++resetCount > 1) {
				throw new IOException("Stream closed");
			}
			super.reset();
		}
	}
}

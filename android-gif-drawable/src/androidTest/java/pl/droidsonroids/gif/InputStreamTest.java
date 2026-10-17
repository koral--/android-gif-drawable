package pl.droidsonroids.gif;

import android.content.res.AssetFileDescriptor;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import pl.droidsonroids.gif.test.R;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static pl.droidsonroids.gif.DecodedGif.indices;
import static pl.droidsonroids.gif.DecodedGif.palette;

@RunWith(AndroidJUnit4.class)
public class InputStreamTest {

	@Test
	public void gifDrawableCreatedFromInputStream() throws Exception {
		final AssetFileDescriptor assetFileDescriptor = InstrumentationRegistry.getInstrumentation()
				.getContext().getResources().openRawResourceFd(R.raw.test);
		final byte[] buffer = new byte[(int) assetFileDescriptor.getDeclaredLength()];
		final FileInputStream inputStream = assetFileDescriptor.createInputStream();
		final int bufferedByteCount = inputStream.read(buffer);
		inputStream.close();
		assetFileDescriptor.close();
		assertEquals(buffer.length, bufferedByteCount);

		final InputStream responseStream = new ByteArrayInputStream(buffer);

		final GifDrawable gifDrawable = new GifDrawable(responseStream);
		assertEquals(GifError.NO_ERROR, gifDrawable.getError());
		assertEquals(278, gifDrawable.getIntrinsicWidth());
		assertEquals(183, gifDrawable.getIntrinsicHeight());
	}

	/**
	 * A stream breaking the {@link InputStream#read(byte[], int, int)} contract by reporting one byte more than it
	 * has put in the buffer, whenever it has filled the whole requested range.
	 */
	private static final class OverReportingInputStream extends BufferedInputStream {
		OverReportingInputStream(final byte[] bytes) {
			super(new ByteArrayInputStream(bytes));
		}

		@Override
		public synchronized int read(final byte[] buffer, final int offset, final int length) throws IOException {
			final int count = super.read(buffer, offset, length);
			return count == length ? count + 1 : count;
		}
	}

	private static byte[] gifWithApplicationData(final int applicationDataSize) {
		final byte[] applicationData = new byte[applicationDataSize];
		Arrays.fill(applicationData, (byte) 'a');
		return new GifBuilder()
				.raw("GIF89a")
				.screen(3, 2, palette("RGBW"), 0)
				.raw(0x21, 0xFF, 11).raw("ABCDEFGH1.0").subBlocks(applicationData)
				.imageDescriptor(0, 0, 3, 2, null, false)
				.raw(2).subBlocks(GifBuilder.lzw(indices("RGBW", "RGB", "BWR"), 2, true))
				.trailer().build();
	}

	/**
	 * The size of the data before the image is varied so that every part of the image data gets to the end of the stream buffer.
	 */
	@Test
	public void streamReportingMoreBytesThanRequestedIsDecodedLikeByteArray() throws Exception {
		for (int applicationDataSize = 7900; applicationDataSize < 8300; applicationDataSize++) {
			final byte[] gif = gifWithApplicationData(applicationDataSize);
			final GifDrawable expected = GifSource.BYTE_ARRAY.open(gif);
			final GifDrawable actual = new GifDrawableBuilder().renderingTriggeredOnDraw(true).from(new OverReportingInputStream(gif)).build();
			try {
				final String message = "application data size " + applicationDataSize;
				assertEquals(message, expected.getNumberOfFrames(), actual.getNumberOfFrames());
				assertEquals(message, GifError.NO_ERROR, actual.getError());
				for (int i = 0; i < expected.getNumberOfFrames(); i++) {
					assertEquals(message, DecodedGif.render(expected.seekToFrameAndGet(i)), DecodedGif.render(actual.seekToFrameAndGet(i)));
				}
				assertEquals(message, GifError.NO_ERROR, actual.getError());
			} finally {
				expected.recycle();
				actual.recycle();
			}
		}
	}

	/**
	 * The stream ends while the buffer is being refilled, in the middle of a read crossing the buffer end.
	 */
	@Test
	public void truncatedAcrossStreamBufferRefillIsDecodedLikeByteArray() {
		for (int applicationDataSize = 8100; applicationDataSize < 8200; applicationDataSize++) {
			final byte[] gif = gifWithApplicationData(applicationDataSize);
			for (int length = 8190; length < gif.length; length++) {
				assertSameOutcome(Arrays.copyOf(gif, length));
			}
		}
	}

	private static void assertSameOutcome(final byte[] truncatedGif) {
		final String expected = withoutFrames(GifSource.BYTE_ARRAY.decodeAll(truncatedGif));
		final String actual = withoutFrames(GifSource.INPUT_STREAM.decodeAll(truncatedGif));
		assertTrue("truncated to " + truncatedGif.length + "\nexpected: " + expected + "\nactual:   " + actual, expected.equals(actual));
	}

	private static String withoutFrames(final GifSource.Outcome outcome) {
		return outcome.toString().replaceFirst(" frames=\\[[^]]*]", "");
	}
}

package pl.droidsonroids.gif;

import android.graphics.Bitmap;

import org.junit.Test;
import org.junit.runner.RunWith;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import static org.junit.Assert.assertEquals;
import static pl.droidsonroids.gif.DecodedGif.palette;
import static pl.droidsonroids.gif.GifBuilder.DISPOSAL_BACKGROUND;
import static pl.droidsonroids.gif.GifBuilder.DISPOSAL_NONE;
import static pl.droidsonroids.gif.GifBuilder.DISPOSAL_PREVIOUS;
import static pl.droidsonroids.gif.GifBuilder.NO_TRANSPARENCY;
import static pl.droidsonroids.gif.GifBuilder.gif;

/**
 * Seeking to a frame gives the same canvas as rendering all frames in order, though seeking skips frames which
 * cannot affect the target one.
 */
@RunWith(AndroidJUnit4.class)
public class SeekingTest {

	private static final int[] RGBW = palette("RGBW");

	/**
	 * Frame 2 covers the screen and has disposal to background, but its transparent pixel shows frame 1. Its own
	 * disposal applies only to the next frame.
	 */
	@Test
	public void frameWithTransparencyAndDisposalToBackgroundIsNotKeyFrame() throws Exception {
		final byte[] bytes = gif(2, 1, RGBW)
				.graphicControl(DISPOSAL_NONE, 10, NO_TRANSPARENCY)
				.image(0, 0, 2, 1, 1)
				.graphicControl(DISPOSAL_NONE, 10, NO_TRANSPARENCY)
				.image(1, 0, 1, 1, 2)
				.graphicControl(DISPOSAL_BACKGROUND, 10, 3)
				.image(0, 0, 2, 1, null, false, new byte[]{3, 1})
				.graphicControl(DISPOSAL_NONE, 10, 3)
				.image(0, 0, 2, 1, null, false, new byte[]{3, 0})
				.trailer()
				.build();
		assertSeekingMatchesRenderingInOrder(bytes, "GG GB GG .R");
	}

	/**
	 * Frame 1 covers the screen and is disposed to background, so the canvas under frame 2 is cleared whatever frame 0
	 * drew.
	 */
	@Test
	public void frameFollowingFullScreenDisposalToBackgroundIsKeyFrame() throws Exception {
		final byte[] bytes = gif(2, 1, RGBW)
				.graphicControl(DISPOSAL_NONE, 10, NO_TRANSPARENCY)
				.image(0, 0, 2, 1, 1)
				.graphicControl(DISPOSAL_BACKGROUND, 10, 3)
				.image(0, 0, 2, 1, null, false, new byte[]{2, 3})
				.graphicControl(DISPOSAL_NONE, 10, 3)
				.image(0, 0, 2, 1, null, false, new byte[]{3, 0})
				.graphicControl(DISPOSAL_NONE, 10, NO_TRANSPARENCY)
				.image(0, 0, 1, 1, 3)
				.trailer()
				.build();
		assertSeekingMatchesRenderingInOrder(bytes, "GG BG .R WR");
	}

	/**
	 * Frame 2 covers the screen and is opaque, but is disposed to previous, i.e. to the canvas drawn by frames 0 and 1.
	 */
	@Test
	public void opaqueFrameDisposedToPreviousIsNotKeyFrame() throws Exception {
		final byte[] bytes = gif(2, 1, RGBW)
				.graphicControl(DISPOSAL_NONE, 10, NO_TRANSPARENCY)
				.image(0, 0, 2, 1, 1)
				.graphicControl(DISPOSAL_NONE, 10, NO_TRANSPARENCY)
				.image(1, 0, 1, 1, 2)
				.graphicControl(DISPOSAL_PREVIOUS, 10, NO_TRANSPARENCY)
				.image(0, 0, 2, 1, 3)
				.graphicControl(DISPOSAL_NONE, 10, NO_TRANSPARENCY)
				.image(1, 0, 1, 1, 3)
				.trailer()
				.build();
		assertSeekingMatchesRenderingInOrder(bytes, "GG GB WW GW");
	}

	/**
	 * Frame 1 covers the screen and is disposed to background. Frame 2 is opaque and covers it, but is disposed to
	 * previous, i.e. to the canvas after frame 1 was disposed, which does not depend on frame 0.
	 */
	@Test
	public void opaqueFrameDisposedToPreviousFollowingDisposalToBackgroundIsKeyFrame() throws Exception {
		final byte[] bytes = gif(2, 1, RGBW)
				.graphicControl(DISPOSAL_NONE, 10, NO_TRANSPARENCY)
				.image(0, 0, 2, 1, 1)
				.graphicControl(DISPOSAL_BACKGROUND, 10, 3)
				.image(0, 0, 2, 1, null, false, new byte[]{2, 3})
				.graphicControl(DISPOSAL_PREVIOUS, 10, NO_TRANSPARENCY)
				.image(0, 0, 2, 1, 3)
				.graphicControl(DISPOSAL_NONE, 10, NO_TRANSPARENCY)
				.image(0, 0, 1, 1, 0)
				.trailer()
				.build();
		assertSeekingMatchesRenderingInOrder(bytes, "GG BG WW R.");
	}

	/**
	 * {@link GifDecoder} takes a buffer on each seek, so the canvas saved for disposal to previous may come from a buffer
	 * of another width than the one it is restored to. Rows of the saved canvas must land on the same rows of the GIF.
	 */
	@Test
	public void disposalToPreviousRestoresCanvasToWiderBuffer() throws Exception {
		assertSeekingWithBufferWidths(new int[]{2, 5}, new int[]{1, 2}, "WW WW WW", "WR GG BB");
		// the canvas is saved again into the snapshot made for the narrower buffer
		assertSeekingWithBufferWidths(new int[]{2, 5, 5}, new int[]{1, 1, 2}, "WW WW WW", "WW WW WW", "WR GG BB");
	}

	@Test
	public void disposalToPreviousRestoresCanvasToNarrowerBuffer() throws Exception {
		assertSeekingWithBufferWidths(new int[]{5, 2}, new int[]{1, 2}, "WW WW WW", "WR GG BB");
	}

	/**
	 * Seeks one {@link GifDecoder} with buffers of the given widths, as tall as the GIF, to the given frames, and
	 * compares the area of the GIF in each buffer, rows separated by spaces. The GIF has rows of different colors drawn
	 * by frame 0, frame 1 covers them and is disposed to previous, frame 2 draws one pixel.
	 */
	private static void assertSeekingWithBufferWidths(final int[] widths, final int[] frames, final String... expected) throws Exception {
		final byte[] bytes = gif(2, 3, RGBW)
				.graphicControl(DISPOSAL_NONE, 10, NO_TRANSPARENCY)
				.image(0, 0, 2, 3, null, false, DecodedGif.indices("RGBW", "RR", "GG", "BB"))
				.graphicControl(DISPOSAL_PREVIOUS, 10, NO_TRANSPARENCY)
				.image(0, 0, 2, 3, 3)
				.graphicControl(DISPOSAL_NONE, 10, NO_TRANSPARENCY)
				.image(0, 0, 1, 1, 3)
				.trailer()
				.build();
		final GifDecoder decoder = new GifDecoder(new InputSource.ByteArraySource(bytes));
		final StringBuilder actual = new StringBuilder();
		try {
			for (int i = 0; i < widths.length; i++) {
				final Bitmap buffer = Bitmap.createBitmap(widths[i], 3, Bitmap.Config.ARGB_8888);
				decoder.seekToFrame(frames[i], buffer);
				final Bitmap gifArea = Bitmap.createBitmap(buffer, 0, 0, 2, 3);
				actual.append(i == 0 ? "" : ", ").append(DecodedGif.render(gifArea).replace('\n', ' '));
				if (gifArea != buffer) {
					gifArea.recycle();
				}
				buffer.recycle();
			}
		} finally {
			decoder.recycle();
		}
		assertEquals(String.join(", ", expected), actual.toString());
	}

	/**
	 * Compares each frame rendered in order with the same frame seeked to on a fresh handle, and from each other frame,
	 * backwards and forwards.
	 */
	private static void assertSeekingMatchesRenderingInOrder(final byte[] bytes, final String expectedInOrder) throws Exception {
		final String[] inOrder = renderInOrder(bytes).split(" ");
		assertEquals("in order", expectedInOrder, String.join(" ", inOrder));
		final StringBuilder expected = new StringBuilder();
		final StringBuilder seeked = new StringBuilder();
		for (int target = 0; target < inOrder.length; target++) {
			expected.append("fresh->").append(target).append(' ').append(inOrder[target]).append('\n');
			seeked.append("fresh->").append(target).append(' ').append(seek(bytes, -1, target)).append('\n');
			for (int start = 0; start < inOrder.length; start++) {
				expected.append(start).append("->").append(target).append(' ').append(inOrder[target]).append('\n');
				seeked.append(start).append("->").append(target).append(' ').append(seek(bytes, start, target)).append('\n');
			}
		}
		assertEquals(expected.toString(), seeked.toString());
	}

	private static String renderInOrder(final byte[] bytes) throws Exception {
		final GifInfoHandle handle = new GifInfoHandle(bytes);
		final Bitmap bitmap = Bitmap.createBitmap(handle.getWidth(), handle.getHeight(), Bitmap.Config.ARGB_8888);
		final StringBuilder frames = new StringBuilder();
		try {
			for (int i = 0; i < handle.getNumberOfFrames(); i++) {
				handle.renderFrame(bitmap);
				frames.append(i == 0 ? "" : " ").append(DecodedGif.render(bitmap));
			}
		} finally {
			handle.recycle();
			bitmap.recycle();
		}
		return frames.toString();
	}

	private static String seek(final byte[] bytes, final int start, final int target) throws Exception {
		final GifInfoHandle handle = new GifInfoHandle(bytes);
		final Bitmap bitmap = Bitmap.createBitmap(handle.getWidth(), handle.getHeight(), Bitmap.Config.ARGB_8888);
		try {
			if (start >= 0) {
				handle.seekToFrame(start, bitmap);
			}
			handle.seekToFrame(target, bitmap);
			return DecodedGif.render(bitmap);
		} finally {
			handle.recycle();
			bitmap.recycle();
		}
	}
}

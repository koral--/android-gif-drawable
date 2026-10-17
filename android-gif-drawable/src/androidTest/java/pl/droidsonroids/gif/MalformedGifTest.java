package pl.droidsonroids.gif;

import android.graphics.Bitmap;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Arrays;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;
import static pl.droidsonroids.gif.DecodedGif.indices;
import static pl.droidsonroids.gif.DecodedGif.palette;
import static pl.droidsonroids.gif.GifBuilder.DISPOSAL_BACKGROUND;
import static pl.droidsonroids.gif.GifBuilder.DISPOSAL_NONE;
import static pl.droidsonroids.gif.GifBuilder.NO_TRANSPARENCY;
import static pl.droidsonroids.gif.GifBuilder.gif;

/**
 * Characterizes malformed GIFs, many of them reproducing bugs reported in the past. Each one is read through every
 * {@link GifSource} and must give the same, expected outcome.
 */
@RunWith(AndroidJUnit4.class)
public class MalformedGifTest {

	private static final int[] RGBW = palette("RGBW");
	private static final String SINGLE_RED_PIXEL = "1x1 loops=1 duration=100 comment=null frames=[R] errors=NO_ERROR,NO_ERROR";

	@Test
	public void notGifFile() {
		assertOutcome("GifIOException NOT_GIF_FILE", new GifBuilder().raw(0x89).raw("PNG").raw(0x0D, 0x0A, 0x1A, 0x0A).raw(0, 0, 0, 0, 0, 0, 0).build());
	}

	@Test
	public void versionIsNotChecked() {
		for (final String header : new String[]{"GIF87a", "GIF88a", "GIFxyz"}) {
			assertOutcome(SINGLE_RED_PIXEL, new GifBuilder().raw(header).screen(1, 1, RGBW, 0).image(0, 0, 1, 1, 0).trailer().build());
		}
	}

	@Test
	public void zeroScreenWidthOrHeight() {
		assertOutcome("GifIOException INVALID_SCR_DIMS", gif(0, 1, RGBW).image(0, 0, 1, 1, 0).trailer().build());
		assertOutcome("GifIOException INVALID_SCR_DIMS", gif(1, 0, RGBW).image(0, 0, 1, 1, 0).trailer().build());
	}

	@Test
	public void noImages() {
		assertOutcome("GifIOException NO_FRAMES", gif(1, 1, RGBW).netscapeLoop(0).comment("no images").trailer().build());
	}

	@Test
	public void trailingGarbageIsIgnored() {
		assertOutcome("2x1 loops=1 duration=100 comment=null frames=[GG] errors=NO_ERROR,NO_ERROR", gif(2, 1, RGBW).image(0, 0, 2, 1, 1).trailer().raw("garbage").raw(0x2C, 0x21, 0).build());
	}

	/**
	 * #667, files written by Giffle contained a stray 0x00 between blocks.
	 */
	@Test
	public void unknownRecordTypeIsSkipped() {
		assertOutcome("2x1 loops=1 duration=300 comment=null frames=[RR, GR, GB] errors=WRONG_RECORD,WRONG_RECORD", gif(2, 1, RGBW)
				.image(0, 0, 2, 1, 0)
				.raw(0)
				.image(0, 0, 1, 1, 1)
				.raw(0x42)
				.image(1, 0, 1, 1, 2)
				.trailer()
				.build());
	}

	/**
	 * #433, NETSCAPE2.0 identifier without the loop count sub-block.
	 */
	@Test
	public void netscapeExtensionWithoutLoopCount() {
		assertOutcome("1x1 loops=1 duration=200 comment=null frames=[R, G] errors=NO_ERROR,NO_ERROR", gif(1, 1, RGBW)
				.raw(0x21, 0xFF, 11).raw("NETSCAPE2.0").raw(0)
				.image(0, 0, 1, 1, 0)
				.image(0, 0, 1, 1, 1)
				.trailer()
				.build());
	}

	@Test
	public void netscapeExtensionWithShortSubBlock() {
		assertOutcome("1x1 loops=1 duration=200 comment=null frames=[R, G] errors=NO_ERROR,NO_ERROR", gif(1, 1, RGBW)
				.raw(0x21, 0xFF, 11).raw("NETSCAPE2.0").raw(1, 1, 0)
				.image(0, 0, 1, 1, 0)
				.image(0, 0, 1, 1, 1)
				.trailer()
				.build());
	}

	/**
	 * A single malformed graphic control extension used to reject the whole file. One shorter than 4 bytes is ignored,
	 * which is lenient on our part: Firefox reads the missing bytes from what follows and fails, Chromium rejects it.
	 */
	@Test
	public void graphicControlExtensionTooShort() {
		assertOutcome("1x1 loops=1 duration=200 comment=null frames=[R, G] errors=NO_ERROR,NO_ERROR", gif(1, 1, RGBW)
				.raw(0x21, 0xF9, 2, 0, 5, 0)
				.image(0, 0, 1, 1, 0)
				.image(0, 0, 1, 1, 1)
				.trailer()
				.build());
	}

	/**
	 * Bytes after the first 4 are ignored, like in Firefox. Chromium rejects an extension of other length than 4.
	 */
	@Test
	public void graphicControlExtensionTooLong() {
		assertOutcome("1x1 loops=1 duration=150 comment=null frames=[R, G] errors=NO_ERROR,NO_ERROR", gif(1, 1, RGBW)
				.raw(0x21, 0xF9, 5, 0, 5, 0, 0, 0xFF, 0)
				.image(0, 0, 1, 1, 0)
				.image(0, 0, 1, 1, 1)
				.trailer()
				.build());
	}

	/**
	 * Sub-blocks after the first one are ignored, like in Firefox, they used to override the first one. Chromium rejects
	 * them.
	 */
	@Test
	public void graphicControlExtensionWithMoreSubBlocks() {
		assertOutcome("1x1 loops=1 duration=150 comment=null frames=[R, G] errors=NO_ERROR,NO_ERROR", gif(1, 1, RGBW)
				.raw(0x21, 0xF9, 4, 0, 5, 0, 0, 4, 0, 9, 0, 0, 0)
				.image(0, 0, 1, 1, 0)
				.image(0, 0, 1, 1, 1)
				.trailer()
				.build());
	}

	/**
	 * 0×0 frames like in the CVE-2019-11932 exploit (#673, #692), they used to cause a double free. They draw nothing.
	 */
	@Test
	public void zeroSizedFrames() {
		assertOutcome("2x1 loops=1 duration=400 comment=null frames=[RR, RR, RR, GR] errors=NO_ERROR,NO_ERROR", gif(2, 1, RGBW)
				.image(0, 0, 2, 1, 0)
				.image(0, 0, 0, 0, null, false, new byte[0])
				.image(0, 0, 0, 0, null, false, new byte[0])
				.image(0, 0, 1, 1, 1)
				.trailer()
				.build());
	}

	@Test
	public void zeroSizedFirstFrame() {
		assertOutcome("2x1 loops=1 duration=200 comment=null frames=[RR, GG] errors=NO_ERROR,NO_ERROR", gif(2, 1, RGBW)
				.image(0, 0, 0, 0, null, false, new byte[0])
				.image(0, 0, 2, 1, 1)
				.trailer()
				.build());
	}

	/**
	 * #678, a huge malformed frame after a valid one caused a heap buffer overflow. Its LZW minimum code size is invalid,
	 * like in {@link #lzwMinimumCodeSizeAbove8()}.
	 */
	@Test
	public void hugeMalformedFrameAfterValidOne() {
		assertOutcome("2x1 loops=1 duration=100 comment=null frames=[GG] errors=READ_FAILED,READ_FAILED", gif(2, 1, RGBW)
				.image(0, 0, 2, 1, 1)
				.imageDescriptor(0, 0, 65535, 65535, null, false)
				.raw(44)
				.subBlocks(new byte[]{1, 2, 3})
				.trailer()
				.build());
	}

	/**
	 * Only the rows within the screen are decoded, the image data of the rest is skipped. Such a frame used to need
	 * a raster of 65535×65535 pixels.
	 */
	@Test
	public void hugeFrameIsCroppedToScreen() {
		final byte[] firstRow = new byte[65535];
		Arrays.fill(firstRow, (byte) 2);
		assertOutcome("2x1 loops=1 duration=200 comment=null frames=[GG, BB] errors=NO_ERROR,NO_ERROR", gif(2, 1, RGBW)
				.image(0, 0, 2, 1, 1)
				.imageDescriptor(0, 0, 65535, 65535, null, false)
				.raw(2)
				.subBlocks(GifBuilder.lzw(firstRow, 2, true))
				.trailer()
				.build());
	}

	/**
	 * #709, #243, #250, #801, frames not confined in the logical screen caused overflows and huge allocations, then
	 * were rejected. They are cropped to the screen.
	 */
	@Test
	public void frameExceedingScreenInOneDimension() {
		assertOutcome("3x2 loops=1 duration=300 comment=null frames=[RRR/RRR, RRG/RRR, BRG/RRR] errors=NO_ERROR,NO_ERROR", gif(3, 2, RGBW)
				.image(0, 0, 3, 2, 0)
				.image(2, 0, 2, 1, 1)
				.image(0, 0, 1, 1, 2)
				.trailer()
				.build());
	}

	@Test
	public void frameAtHugeOffset() {
		assertOutcome("3x2 loops=1 duration=200 comment=null frames=[RRR/RRR, RRR/RRR] errors=NO_ERROR,NO_ERROR", gif(3, 2, RGBW)
				.image(0, 0, 3, 2, 0)
				.image(26020, 28016, 1, 1, 1)
				.trailer()
				.build());
	}

	/**
	 * Browsers enlarge the screen to fit the first frame, here it is cropped like any other frame.
	 */
	@Test
	public void firstFrameExceedingScreen() {
		assertOutcome("2x2 loops=1 duration=200 comment=null frames=[RR/RR, GR/RR] errors=NO_ERROR,NO_ERROR", gif(2, 2, RGBW)
				.image(0, 0, 2, 3, 0)
				.image(0, 0, 1, 1, 1)
				.trailer()
				.build());
	}

	/**
	 * Rows of the last interlacing pass below the screen are not decoded, here the image data ends before them.
	 */
	@Test
	public void interlacedFrameExceedingScreen() {
		// Rows 0, 2 and 1 in the interlaced order, row 3 is missing
		assertOutcome("2x3 loops=1 duration=200 comment=null frames=[RR/RR/RR, RR/GG/BB] errors=NO_ERROR,NO_ERROR", gif(2, 3, RGBW)
				.image(0, 0, 2, 3, 0)
				.imageDescriptor(0, 1, 2, 4, null, true)
				.raw(2)
				.subBlocks(GifBuilder.lzw(indices("RGBW", "GG", "WW", "BB"), 2, true))
				.trailer()
				.build());
	}

	@Test
	public void frameExceedingScreenWithSampleSize() throws Exception {
		final byte[] gif = gif(4, 2, RGBW)
				.image(0, 0, 4, 2, 0)
				.image(2, 0, 4, 2, null, false, indices("RGBW", "GBGB", "BBBB"))
				.trailer()
				.build();
		final GifOptions options = new GifOptions();
		options.setInSampleSize(2);

		final DecodedGif decoded = DecodedGif.decode(new InputSource.ByteArraySource(gif), options);

		assertEquals(2, decoded.width);
		assertEquals(1, decoded.height);
		assertArrayEquals(new String[]{"RR", "RG"}, decoded.frames);
	}

	/**
	 * Rows of the raster are kept from every sampleSize-th row of the frame, the second one here from a row which is
	 * not decoded. It keeps the canvas instead of showing what is left in the raster from the first frame.
	 */
	@Test
	public void damagedFrameWithSampleSize() throws Exception {
		final byte[] gif = gif(2, 4, RGBW)
				.image(0, 0, 2, 4, null, false, indices("RGBW", "RR", "RR", "BB", "BB"))
				.image(0, 2, 2, 2, 1)
				.imageDescriptor(0, 0, 2, 4, null, false)
				.raw(2)
				.subBlocks(GifBuilder.lzw(indices("RGBW", "WW", "WW"), 2, true))
				.trailer()
				.build();
		final GifOptions options = new GifOptions();
		options.setInSampleSize(2);

		final DecodedGif decoded = DecodedGif.decode(new InputSource.ByteArraySource(gif), options);

		assertArrayEquals(new String[]{"R\nB", "R\nG", "W\nG"}, decoded.frames);
	}

	/**
	 * Frames whose pixels to decode exceed 4 times the screen area, or 2^20 for small screens, are not drawn, like
	 * frames which cannot be decoded at all. Decoding a frame of 65535×65535 pixels takes seconds. All rows of
	 * interlaced frames are counted.
	 */
	@Test
	public void interlacedFrameOverDecodingBudget() {
		assertOutcome("1x1 loops=1 duration=400 comment=null frames=[R, G, G, W] errors=NO_ERROR,IMG_NOT_CONFINED", gif(1, 1, RGBW)
				.image(0, 0, 1, 1, 0)
				.image(0, 0, 1000, 1000, null, true, filled(1000 * 1000, 1))
				.image(0, 0, 1100, 1000, null, true, filled(1100 * 1000, 2))
				.image(0, 0, 1, 1, 3)
				.trailer()
				.build());
	}

	/**
	 * Rows of frames which are not interlaced are counted down to the last one within the screen. Placed one row lower,
	 * the same huge frame fits in the budget.
	 */
	@Test
	public void frameOverDecodingBudget() {
		final byte[] rows = filled(65535 * 16, 1);
		final String red = repeat("R", 17);
		final String green = "R/" + repeat("G", 16);
		assertOutcome("1x17 loops=1 duration=300 comment=null frames=[" + red + ", " + green + ", " + green + "] errors=NO_ERROR,IMG_NOT_CONFINED", gif(1, 17, RGBW)
				.image(0, 0, 1, 17, 0)
				.imageDescriptor(0, 1, 65535, 65535, null, false)
				.raw(2)
				.subBlocks(GifBuilder.lzw(rows, 2, true))
				.imageDescriptor(0, 0, 65535, 65535, null, false)
				.raw(2)
				.subBlocks(GifBuilder.lzw(rows, 2, true))
				.trailer()
				.build());
	}

	@Test
	public void lzwMinimumCodeSizeAbove8() {
		assertOutcome("2x1 loops=1 duration=100 comment=null frames=[RR] errors=READ_FAILED,READ_FAILED", gif(2, 1, RGBW)
				.image(0, 0, 2, 1, 0)
				.imageDescriptor(0, 0, 2, 1, null, false)
				.raw(9)
				.subBlocks(GifBuilder.lzw(new byte[]{1, 1}, 9, true))
				.trailer()
				.build());
	}

	@Test
	public void lzwMinimumCodeSizeBelow2() {
		assertOutcome("2x1 loops=1 duration=100 comment=null frames=[GR] errors=NO_ERROR,NO_ERROR", gif(2, 1, RGBW)
				.imageDescriptor(0, 0, 2, 1, null, false)
				.raw(1)
				.subBlocks(GifBuilder.lzw(new byte[]{1, 0}, 1, true))
				.trailer()
				.build());
	}

	@Test
	public void lzwCodeNotInTable() {
		// clear code (4), then 7 which is not defined yet, 3 bits each
		assertOutcome("2x1 loops=1 duration=200 comment=null frames=[GG, GG] errors=NO_ERROR,IMAGE_DEFECT", gif(2, 1, RGBW)
				.image(0, 0, 2, 1, 1)
				.imageDescriptor(0, 0, 2, 1, null, false)
				.raw(2)
				.subBlocks(new byte[]{(byte) 0b00_111_100, 0b0_101})
				.trailer()
				.build());
	}

	/**
	 * Rows decoded before the invalid code are drawn, the rest keep the canvas. Decoding continues with the next frame.
	 */
	@Test
	public void lzwCodeNotInTableAfterFirstRow() {
		// clear code (4), 1 for the first row, then 7 which is not defined yet, 3 bits each
		assertOutcome("1x3 loops=1 duration=300 comment=null frames=[R/R/R, G/R/R, W/R/R] errors=NO_ERROR,IMAGE_DEFECT", gif(1, 3, RGBW)
				.image(0, 0, 1, 3, 0)
				.imageDescriptor(0, 0, 1, 3, null, false)
				.raw(2)
				.subBlocks(new byte[]{(byte) 0b11_001_100, 0b1})
				.image(0, 0, 1, 1, 3)
				.trailer()
				.build());
	}

	@Test
	public void lzwDataEndingBeforeAllPixels() {
		assertOutcome("2x2 loops=1 duration=200 comment=null frames=[GG/GG, BW/GG] errors=NO_ERROR,EOF_TOO_SOON", gif(2, 2, RGBW)
				.image(0, 0, 2, 2, 1)
				.imageDescriptor(0, 0, 2, 2, null, false)
				.raw(2)
				.subBlocks(GifBuilder.lzw(new byte[]{2, 3}, 2, true))
				.trailer()
				.build());
	}

	@Test
	public void lzwDataLongerThanImage() {
		assertOutcome("2x1 loops=1 duration=200 comment=null frames=[BW, GW] errors=NO_ERROR,NO_ERROR", gif(2, 1, RGBW)
				.imageDescriptor(0, 0, 2, 1, null, false)
				.raw(2)
				.subBlocks(GifBuilder.lzw(new byte[]{2, 3, 0, 1, 2, 3}, 2, true))
				.image(0, 0, 1, 1, 1)
				.trailer()
				.build());
	}

	@Test
	public void interlacedFrameWithTooFewRows() {
		assertOutcome("1x4 loops=1 duration=200 comment=null frames=[W/W/W/W, R/W/G/W] errors=NO_ERROR,EOF_TOO_SOON", gif(1, 4, RGBW)
				.image(0, 0, 1, 4, 3)
				.imageDescriptor(0, 0, 1, 4, null, true)
				.raw(2)
				.subBlocks(GifBuilder.lzw(new byte[]{0, 1}, 2, true))
				.trailer()
				.build());
	}

	/**
	 * Disposal of a frame is skipped when the next one is opaque and covers it, unless the next one is damaged. Its rows
	 * which are not decoded keep the disposed canvas.
	 */
	@Test
	public void damagedFrameAfterFrameDisposedToBackground() {
		assertOutcome("2x2 loops=1 duration=200 comment=null frames=[GG/GG, WW/..] errors=NO_ERROR,EOF_TOO_SOON", gif(2, 2, RGBW)
				.graphicControl(DISPOSAL_BACKGROUND, 10, NO_TRANSPARENCY)
				.image(0, 0, 2, 2, 1)
				.imageDescriptor(0, 0, 2, 2, null, false)
				.raw(2)
				.subBlocks(GifBuilder.lzw(new byte[]{3, 3}, 2, true))
				.trailer()
				.build());
	}

	/**
	 * Seeking skips the frames before an opaque frame covering the screen, unless that frame is damaged. Its rows which
	 * are not decoded show the frames before it.
	 */
	@Test
	public void seekingToDamagedFrameCoveringScreen() throws Exception {
		final byte[] gif = gif(2, 2, RGBW)
				.image(0, 0, 2, 2, 1)
				.image(0, 0, 1, 1, 2)
				.imageDescriptor(0, 0, 2, 2, null, false)
				.raw(2)
				.subBlocks(GifBuilder.lzw(new byte[]{3, 3}, 2, true))
				.image(1, 1, 1, 1, 2)
				.trailer()
				.build();
		final Bitmap bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
		final StringBuilder inOrder = new StringBuilder();
		final StringBuilder seeked = new StringBuilder();
		try {
			GifInfoHandle handle = new GifInfoHandle(gif);
			try {
				for (int i = 0; i < 4; i++) {
					handle.renderFrame(bitmap);
					inOrder.append(DecodedGif.render(bitmap).replace('\n', '/')).append(' ');
				}
			} finally {
				handle.recycle();
			}
			for (int target = 2; target < 4; target++) {
				handle = new GifInfoHandle(gif);
				try {
					handle.seekToFrame(target, bitmap);
					seeked.append(DecodedGif.render(bitmap).replace('\n', '/')).append(' ');
				} finally {
					handle.recycle();
				}
			}
		} finally {
			bitmap.recycle();
		}
		assertEquals("GG/GG BG/GG WW/GG WW/GB ", inOrder.toString());
		assertEquals("WW/GG WW/GB ", seeked.toString());
	}

	/**
	 * Color tables always have 256 entries, the ones not in the file are black.
	 */
	@Test
	public void backgroundColorIndexOutsideColorTable() {
		assertOutcome("2x1 loops=1 duration=100 comment=null frames=[GK] errors=NO_ERROR,NO_ERROR", new GifBuilder().raw("GIF89a")
				.screen(2, 1, palette("RG"), 200)
				.image(0, 0, 1, 1, 1)
				.trailer()
				.build());
	}

	@Test
	public void transparentColorIndexOutsideColorTable() {
		assertOutcome("2x1 loops=1 duration=100 comment=null frames=[RG] errors=NO_ERROR,NO_ERROR", gif(2, 1, palette("RG"))
				.graphicControl(DISPOSAL_NONE, 10, 200)
				.image(0, 0, 2, 1, null, false, indices("RG", "RG"))
				.trailer()
				.build());
	}

	/**
	 * Color tables always have 256 entries, the ones not in the file are black.
	 */
	@Test
	public void pixelIndexOutsideColorTable() {
		assertOutcome("2x1 loops=1 duration=100 comment=null frames=[GK] errors=NO_ERROR,NO_ERROR", gif(2, 1, palette("RG"))
				.graphicControl(DISPOSAL_NONE, 10, NO_TRANSPARENCY)
				.image(0, 0, 2, 1, null, false, new byte[]{1, 7})
				.trailer()
				.build());
	}

	@Test
	public void inputStreamWithoutMarkSupportIsRejected() throws Exception {
		final byte[] gif = gif(1, 1, RGBW).image(0, 0, 1, 1, 0).trailer().build();
		final InputStream stream = new ByteArrayInputStream(gif) {
			@Override
			public boolean markSupported() {
				return false;
			}
		};
		try {
			new GifDrawable(stream);
			fail("Expected IllegalArgumentException");
		} catch (IllegalArgumentException expected) {
			assertEquals("InputStream does not support marking", expected.getMessage());
		}
	}

	private static byte[] filled(final int length, final int colorIndex) {
		final byte[] indices = new byte[length];
		Arrays.fill(indices, (byte) colorIndex);
		return indices;
	}

	private static String repeat(final String row, final int count) {
		final StringBuilder rows = new StringBuilder(row);
		for (int i = 1; i < count; i++) {
			rows.append('/').append(row);
		}
		return rows.toString();
	}

	private static void assertOutcome(final String expected, final byte[] gif) {
		final StringBuilder differences = new StringBuilder();
		for (final GifSource source : GifSource.values()) {
			final String actual = source.decodeAll(gif).toString();
			if (!expected.equals(actual)) {
				differences.append('\n').append(source).append(": ").append(actual);
			}
		}
		if (differences.length() > 0) {
			fail("expected: " + expected + differences);
		}
	}
}

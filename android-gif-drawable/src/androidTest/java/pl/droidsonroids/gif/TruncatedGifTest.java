package pl.droidsonroids.gif;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Arrays;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import static org.junit.Assert.assertTrue;
import static pl.droidsonroids.gif.DecodedGif.indices;
import static pl.droidsonroids.gif.DecodedGif.palette;
import static pl.droidsonroids.gif.GifBuilder.DISPOSAL_BACKGROUND;
import static pl.droidsonroids.gif.GifBuilder.DISPOSAL_NONE;
import static pl.droidsonroids.gif.GifBuilder.NO_TRANSPARENCY;

/**
 * Characterizes GIFs cut off at every possible byte, as in incomplete downloads, read through every kind of source.
 */
@RunWith(AndroidJUnit4.class)
public class TruncatedGifTest {

	private static final String FIRST_FRAME = "RGB/BWR";
	private static final String SECOND_FRAME = "RGB/BRW";

	private final byte[] gif;
	private final int screenEnd;
	private final int firstImageDescriptorEnd;
	private final int firstFrameEnd;
	private final int secondImageDescriptorEnd;
	private final int secondFrameEnd;

	public TruncatedGifTest() {
		final GifBuilder builder = new GifBuilder()
				.raw("GIF89a")
				.screen(3, 2, palette("RGBW"), 0);
		screenEnd = builder.size();
		builder.netscapeLoop(2)
				.comment("hi")
				.graphicControl(DISPOSAL_NONE, 5, NO_TRANSPARENCY)
				.imageDescriptor(0, 0, 3, 2, null, false);
		firstImageDescriptorEnd = builder.size();
		builder.raw(2).subBlocks(GifBuilder.lzw(indices("RGBW", "RGB", "BWR"), 2, true));
		firstFrameEnd = builder.size();
		builder.graphicControl(DISPOSAL_BACKGROUND, 7, 1)
				.imageDescriptor(1, 0, 2, 2, palette("GBRW"), true);
		secondImageDescriptorEnd = builder.size();
		builder.raw(2).subBlocks(GifBuilder.lzw(GifBuilder.interlace(indices("GBRW", "GB", "RW"), 2, 2), 2, true));
		secondFrameEnd = builder.size();
		gif = builder.trailer().build();
	}

	@Test
	public void completeFileIsDecoded() {
		for (final GifSource source : GifSource.values()) {
			assertOutcome(source, gif.length,
					"3x2 loops=3 duration=120 comment=hi frames=[" + FIRST_FRAME + ", " + SECOND_FRAME + "] errors=NO_ERROR,NO_ERROR");
		}
	}

	@Test
	public void missingTrailerIsReportedAfterDecodingAllFrames() {
		for (final GifSource source : GifSource.values()) {
			assertOutcome(source, secondFrameEnd,
					"3x2 loops=3 duration=120 comment=hi frames=[" + FIRST_FRAME + ", " + SECOND_FRAME + "] errors=READ_FAILED,READ_FAILED");
		}
	}

	@Test
	public void emptyInputCannotBeRead() {
		for (final GifSource source : GifSource.values()) {
			final GifError expected = source == GifSource.DIRECT_BYTE_BUFFER ? GifError.INVALID_BYTE_BUFFER : GifError.READ_FAILED;
			assertOutcome(source, 0, "GifIOException " + expected);
		}
	}

	@Test
	public void truncatedHeaderCannotBeRead() {
		assertOutcomeInRange(1, 6, "GifIOException " + GifError.READ_FAILED);
	}

	@Test
	public void truncatedScreenDescriptorOrGlobalColorTable() {
		assertOutcomeInRange(6, screenEnd, "GifIOException " + GifError.NO_SCRN_DSCR);
	}

	/**
	 * Up to the LZW minimum code size, which used to be read from uninitialized memory.
	 */
	@Test
	public void truncatedBeforeFirstImageData() {
		assertOutcomeInRange(screenEnd, firstImageDescriptorEnd + 1, "GifIOException " + GifError.NO_FRAMES);
	}

	@Test
	public void truncatedBeforeSecondImageData() {
		assertOutcomeInRange(firstFrameEnd, secondImageDescriptorEnd + 1,
				"3x2 loops=3 duration=50 comment=hi frames=[" + FIRST_FRAME + "] errors=READ_FAILED,READ_FAILED");
	}

	/**
	 * Rows which are not decoded keep the canvas. Image data sub-blocks are read whole, here the image data is a single
	 * sub-block, so either all rows are decoded or none.
	 */
	@Test
	public void truncatedInFirstImageData() {
		assertOutcomeInRange(firstImageDescriptorEnd + 1, firstFrameEnd - 1,
				"3x2 loops=3 duration=50 comment=hi frames=[RRR/RRR] errors=READ_FAILED,READ_FAILED");
	}

	@Test
	public void truncatedInSecondImageData() {
		assertOutcomeInRange(secondImageDescriptorEnd + 1, secondFrameEnd - 1,
				"3x2 loops=3 duration=120 comment=hi frames=[" + FIRST_FRAME + ", " + FIRST_FRAME + "] errors=READ_FAILED,READ_FAILED");
	}

	/**
	 * All pixels are decoded before the block terminator is needed, so the frame is drawn whole.
	 */
	@Test
	public void missingImageDataTerminator() {
		assertOutcomeInRange(firstFrameEnd - 1, firstFrameEnd,
				"3x2 loops=3 duration=50 comment=hi frames=[" + FIRST_FRAME + "] errors=READ_FAILED,READ_FAILED");
		assertOutcomeInRange(secondFrameEnd - 1, secondFrameEnd,
				"3x2 loops=3 duration=120 comment=hi frames=[" + FIRST_FRAME + ", " + SECOND_FRAME + "] errors=READ_FAILED,READ_FAILED");
	}

	/**
	 * The end of the stream is reached when refilling the stream buffer, the rest of the buffer holds bytes of the
	 * previous fill. Input streams used to read them as image data.
	 */
	@Test
	public void truncatedInImageDataAfterStreamBufferRefill() {
		final byte[] applicationData = new byte[10000];
		Arrays.fill(applicationData, (byte) 'a');
		final GifBuilder builder = new GifBuilder()
				.raw("GIF89a")
				.screen(3, 2, palette("RGBW"), 0)
				.raw(0x21, 0xFF, 11).raw("ABCDEFGH1.0").subBlocks(applicationData)
				.imageDescriptor(0, 0, 3, 2, null, false);
		final int imageDescriptorEnd = builder.size();
		final byte[] largeGif = builder.raw(2).subBlocks(GifBuilder.lzw(indices("RGBW", "RGB", "BWR"), 2, true)).build();
		for (final GifSource source : GifSource.values()) {
			for (int length = imageDescriptorEnd + 1; length < largeGif.length - 1; length++) {
				assertOutcome(source, Arrays.copyOf(largeGif, length),
						"3x2 loops=1 duration=100 comment=null frames=[RRR/RRR] errors=READ_FAILED,READ_FAILED");
			}
		}
	}

	private void assertOutcomeInRange(final int fromLength, final int toLengthExclusive, final String expected) {
		assertTrue("empty range", fromLength < toLengthExclusive);
		for (final GifSource source : GifSource.values()) {
			for (int length = fromLength; length < toLengthExclusive; length++) {
				assertOutcome(source, length, expected);
			}
		}
	}

	private void assertOutcome(final GifSource source, final int length, final String expected) {
		assertOutcome(source, Arrays.copyOf(gif, length), expected);
	}

	private static void assertOutcome(final GifSource source, final byte[] truncatedGif, final String expected) {
		final String actual = source.decodeAll(truncatedGif).toString();
		assertTrue(source + " truncated to " + truncatedGif.length + "\nexpected: " + expected + "\nactual:   " + actual, expected.equals(actual));
	}
}

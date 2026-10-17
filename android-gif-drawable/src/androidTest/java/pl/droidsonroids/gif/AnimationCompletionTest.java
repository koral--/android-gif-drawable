package pl.droidsonroids.gif;

import android.graphics.Bitmap;
import android.os.SystemClock;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import static org.junit.Assert.assertEquals;
import static pl.droidsonroids.gif.DecodedGif.palette;
import static pl.droidsonroids.gif.GifBuilder.DISPOSAL_BACKGROUND;
import static pl.droidsonroids.gif.GifBuilder.DISPOSAL_NONE;
import static pl.droidsonroids.gif.GifBuilder.NO_TRANSPARENCY;
import static pl.droidsonroids.gif.GifBuilder.gif;

/**
 * Characterizes what happens once a finite animation is completed. Its last frame stays shown.
 */
@RunWith(AndroidJUnit4.class)
public class AnimationCompletionTest {

	private static final int[] RGBW = palette("RGBW");
	/**
	 * Played once, the first frame is disposed to background, so drawing the last frame over anything else than
	 * the first one shows.
	 */
	private static final byte[] TWO_FRAMES = gif(3, 1, RGBW)
			.graphicControl(DISPOSAL_BACKGROUND, 10, NO_TRANSPARENCY)
			.image(0, 0, 3, 1, 0)
			.graphicControl(DISPOSAL_NONE, 10, NO_TRANSPARENCY)
			.image(0, 0, 1, 1, 1)
			.trailer()
			.build();

	private Bitmap bitmap;

	@Before
	public void setUp() {
		bitmap = Bitmap.createBitmap(3, 1, Bitmap.Config.ARGB_8888);
	}

	@After
	public void tearDown() {
		bitmap.recycle();
	}

	/**
	 * GifDrawable.start() after the animation completed, e.g. on setVisible(true) when the app comes back to the
	 * foreground, renders one more frame.
	 */
	@Test
	public void renderingAfterCompletionKeepsLastFrame() throws Exception {
		final GifInfoHandle handle = new GifInfoHandle(TWO_FRAMES);
		try {
			assertEquals("RRR G..(end) G..(end) G..(end) ", renderFrames(handle, 4));
		} finally {
			handle.recycle();
		}
	}

	@Test
	public void renderingStaticGifAgainKeepsItsFrame() throws Exception {
		final GifInfoHandle handle = new GifInfoHandle(gif(3, 1, RGBW).image(0, 0, 2, 1, 1).trailer().build());
		try {
			assertEquals("GGR(end) GGR(end) GGR(end) ", renderFrames(handle, 3));
		} finally {
			handle.recycle();
		}
	}

	@Test
	public void animationStaysCompleted() throws Exception {
		final GifInfoHandle handle = new GifInfoHandle(TWO_FRAMES);
		final StringBuilder states = new StringBuilder();
		try {
			for (int i = 0; i < 4; i++) {
				handle.renderFrame(bitmap);
				handle.saveRemainder();
				states.append("completed=").append(handle.isAnimationCompleted())
						.append(" loop=").append(handle.getCurrentLoop())
						.append(" resumes=").append(handle.restoreRemainder() != -1).append(' ');
			}
		} finally {
			handle.recycle();
		}
		assertEquals("completed=false loop=0 resumes=true completed=true loop=1 resumes=false "
				+ "completed=true loop=1 resumes=false completed=true loop=1 resumes=false ", states.toString());
	}

	@Test
	public void resetAfterCompletionReplaysAnimation() throws Exception {
		final GifInfoHandle handle = new GifInfoHandle(TWO_FRAMES);
		try {
			renderFrames(handle, 3);
			assertEquals(true, handle.reset());
			assertEquals(false, handle.isAnimationCompleted());
			assertEquals("RRR G..(end) ", renderFrames(handle, 2));
		} finally {
			handle.recycle();
		}
	}

	@Test
	public void seekingToLastFrameAfterCompletionKeepsIt() throws Exception {
		final GifInfoHandle handle = new GifInfoHandle(TWO_FRAMES);
		try {
			renderFrames(handle, 2);
			handle.seekToFrame(1, bitmap);
			assertEquals("G..", DecodedGif.render(bitmap));
			assertEquals(true, handle.isAnimationCompleted());
		} finally {
			handle.recycle();
		}
	}

	/**
	 * The last frame is drawn again when the animation goes on after it, but the input has no more frames to read.
	 */
	@Test
	public void increasingLoopCountAfterCompletionKeepsLastFrame() throws Exception {
		final GifInfoHandle handle = new GifInfoHandle(TWO_FRAMES);
		try {
			renderFrames(handle, 2);
			handle.setLoopCount(2);
			handle.renderFrame(bitmap);
			assertEquals("G..", DecodedGif.render(bitmap));
		} finally {
			handle.recycle();
		}
	}

	/**
	 * The same as {@link #renderingAfterCompletionKeepsLastFrame()} through the public API: start() is called on
	 * a drawable whose animation completed, e.g. by an app in onResume().
	 */
	@Test
	public void startingCompletedAnimationKeepsLastFrame() throws Exception {
		final GifDrawable drawable = new GifDrawable(TWO_FRAMES);
		final StringBuilder frames = new StringBuilder();
		try {
			final long deadline = SystemClock.uptimeMillis() + 5000;
			while (!drawable.isAnimationCompleted() && SystemClock.uptimeMillis() < deadline) {
				Thread.sleep(20);
			}
			Thread.sleep(200);
			appendState(frames, drawable);
			for (int i = 0; i < 2; i++) {
				drawable.start();
				Thread.sleep(300);
				appendState(frames, drawable);
			}
		} finally {
			drawable.recycle();
		}
		assertEquals("G.. completed=true loop=0 G.. completed=true loop=0 G.. completed=true loop=0 ", frames.toString());
	}

	private String renderFrames(final GifInfoHandle handle, final int count) {
		final StringBuilder frames = new StringBuilder();
		for (int i = 0; i < count; i++) {
			final long delay = handle.renderFrame(bitmap);
			frames.append(DecodedGif.render(bitmap)).append(delay < 0 ? "(end) " : " ");
		}
		return frames.toString();
	}

	private static void appendState(final StringBuilder states, final GifDrawable drawable) {
		states.append(DecodedGif.render(drawable.getCurrentFrame()))
				.append(" completed=").append(drawable.isAnimationCompleted())
				.append(" loop=").append(drawable.getCurrentLoop())
				.append(' ');
	}
}

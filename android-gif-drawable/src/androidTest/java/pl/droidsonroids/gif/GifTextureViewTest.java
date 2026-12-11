package pl.droidsonroids.gif;

import android.graphics.SurfaceTexture;
import android.os.Build;
import android.os.SystemClock;
import android.widget.FrameLayout;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.HashSet;
import java.util.Set;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import pl.droidsonroids.gif.test.R;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;
import static org.junit.Assume.assumeTrue;

/**
 * Checks that GifTextureView renders on a thread only while it is attached to a window.
 */
@RunWith(AndroidJUnit4.class)
public class GifTextureViewTest {

	private static final String RENDER_THREAD_NAME = "GifRenderThread";
	private static final long TIMEOUT_MILLIS = 5000;

	@Test
	public void viewNeverAttachedRunsNoRenderThread() {
		final Set<Thread> threadsBefore = renderThreads();
		final GifTextureView[] view = new GifTextureView[1];
		InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
			view[0] = new GifTextureView(InstrumentationRegistry.getInstrumentation().getContext());
			view[0].setInputSource(new InputSource.ResourcesSource(
					InstrumentationRegistry.getInstrumentation().getContext().getResources(), R.raw.test));
		});

		// a thread started for a view without a window would wait for its surface forever, keeping the view
		SystemClock.sleep(500);
		final Set<Thread> threadsAfter = renderThreads();
		threadsAfter.removeAll(threadsBefore);
		assertEquals(0, threadsAfter.size());
	}

	@Test
	public void renderThreadStopsOnDetachAndStartsAgainOnAttach() {
		// The graphics driver of the x86_64 API 37 emulator image aborts the process when the surface of the view attached
		// again is locked (GoldfishMapper::readFromHost: Assertion failed: !rcEnc->featureInfo()->hasReadColorBufferDma).
		// The test passes on arm64 emulators of API 37 and on the other API levels.
		assumeFalse("aborts in the graphics driver of x86_64 API 37 emulators",
				Build.VERSION.SDK_INT == 37 && "ranchu".equals(Build.HARDWARE) && "x86_64".equals(Build.SUPPORTED_ABIS[0]));
		try (ActivityScenario<TestActivity> scenario = ActivityScenario.launch(TestActivity.class)) {
			final Set<Thread> threadsBefore = renderThreads();
			final GifTextureView[] view = new GifTextureView[1];
			final FrameLayout[] container = new FrameLayout[1];
			scenario.onActivity(activity -> {
				container[0] = new FrameLayout(activity);
				activity.setContentView(container[0]);
				view[0] = new GifTextureView(activity);
				view[0].setInputSource(new InputSource.ResourcesSource(
						InstrumentationRegistry.getInstrumentation().getContext().getResources(), R.raw.test));
				container[0].addView(view[0]);
			});
			final Set<Thread> firstThreads = awaitRenderThreads(threadsBefore, 1);
			assertEquals(1, firstThreads.size());

			scenario.onActivity(activity -> container[0].removeView(view[0]));
			assertEquals(0, awaitRenderThreads(threadsBefore, 0).size());

			scenario.onActivity(activity -> container[0].addView(view[0]));
			final Set<Thread> secondThreads = awaitRenderThreads(threadsBefore, 1);
			assertEquals(1, secondThreads.size());
			assertNotEquals(firstThreads, secondThreads);
		}
	}

	@Test
	public void surfaceTextureIsReleasedOnDetach() {
		assumeTrue("SurfaceTexture.isReleased() needs API 26", Build.VERSION.SDK_INT >= Build.VERSION_CODES.O);
		try (ActivityScenario<TestActivity> scenario = ActivityScenario.launch(TestActivity.class)) {
			final GifTextureView[] view = new GifTextureView[1];
			final FrameLayout[] container = new FrameLayout[1];
			scenario.onActivity(activity -> {
				container[0] = new FrameLayout(activity);
				activity.setContentView(container[0]);
				view[0] = new GifTextureView(activity);
				view[0].setInputSource(new InputSource.ResourcesSource(
						InstrumentationRegistry.getInstrumentation().getContext().getResources(), R.raw.test));
				container[0].addView(view[0]);
			});
			final SurfaceTexture[] surfaceTexture = new SurfaceTexture[1];
			final long deadline = SystemClock.uptimeMillis() + TIMEOUT_MILLIS;
			do {
				SystemClock.sleep(20);
				scenario.onActivity(activity -> surfaceTexture[0] = view[0].getSurfaceTexture());
			} while (surfaceTexture[0] == null && SystemClock.uptimeMillis() < deadline);
			assertNotNull(surfaceTexture[0]);

			scenario.onActivity(activity -> container[0].removeView(view[0]));
			assertTrue(surfaceTexture[0].isReleased());
		}
	}

	private static Set<Thread> awaitRenderThreads(final Set<Thread> threadsBefore, final int count) {
		final long deadline = SystemClock.uptimeMillis() + TIMEOUT_MILLIS;
		Set<Thread> threads;
		do {
			threads = renderThreads();
			threads.removeAll(threadsBefore);
			if (threads.size() == count) {
				break;
			}
			SystemClock.sleep(20);
		} while (SystemClock.uptimeMillis() < deadline);
		return threads;
	}

	private static Set<Thread> renderThreads() {
		final Set<Thread> threads = new HashSet<>();
		for (final Thread thread : Thread.getAllStackTraces().keySet()) {
			if (RENDER_THREAD_NAME.equals(thread.getName()) && thread.isAlive()) {
				threads.add(thread);
			}
		}
		return threads;
	}
}

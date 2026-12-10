package pl.droidsonroids.gif;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.InputStream;
import java.lang.ref.WeakReference;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static pl.droidsonroids.gif.DecodedGif.palette;
import static pl.droidsonroids.gif.GifBuilder.gif;

/**
 * Sources are released when opening fails.
 */
@RunWith(AndroidJUnit4.class)
public class StreamOpenFailureTest {

	@Test
	public void streamIsReleasedWhenHeaderIsTruncated() throws Exception {
		assertStreamReleasedAfterFailedOpen("GIF89a".getBytes("US-ASCII"));
	}

	@Test
	public void streamIsReleasedWhenThereAreNoFrames() throws Exception {
		assertStreamReleasedAfterFailedOpen(gif(1, 1, palette("RG")).trailer().build());
	}

	@Test
	public void temporaryDescriptorIsClosedWhenDescriptorIsInvalid() throws Exception {
		final int before = openDescriptorCount();
		for (int i = 0; i < 200; i++) {
			try {
				new GifInfoHandle(new FileDescriptor());
				throw new AssertionError("Expected GifIOException");
			} catch (GifIOException expected) {
				// invalid descriptor
			}
		}
		final int after = openDescriptorCount();
		assertTrue(before + " descriptors open before, " + after + " after", after <= before + 10);
	}

	private static void assertStreamReleasedAfterFailedOpen(final byte[] bytes) throws Exception {
		final WeakReference<?>[] references = openStream(bytes);
		for (int i = 0; i < 20 && (references[0].get() != null || references[1].get() != null); i++) {
			Runtime.getRuntime().gc();
			System.runFinalization();
			Thread.sleep(50);
		}
		assertNull("control object collected", references[1].get());
		assertNull("stream collected", references[0].get());
	}

	/**
	 * Separate method, so no local variable keeps the stream reachable.
	 */
	private static WeakReference<?>[] openStream(final byte[] bytes) {
		final InputStream stream = new BufferedInputStream(new ByteArrayInputStream(bytes));
		GifIOException exception = null;
		try {
			new GifInfoHandle(stream);
		} catch (GifIOException e) {
			exception = e;
		}
		assertNotNull("opening failed", exception);
		return new WeakReference<?>[]{new WeakReference<>(stream), new WeakReference<>(new Object())};
	}

	private static int openDescriptorCount() {
		final String[] descriptors = new File("/proc/self/fd").list();
		if (descriptors == null) {
			throw new IllegalStateException("Cannot list /proc/self/fd");
		}
		return descriptors.length;
	}
}

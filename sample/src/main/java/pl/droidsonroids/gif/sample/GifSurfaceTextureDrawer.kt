package pl.droidsonroids.gif.sample

import android.graphics.SurfaceTexture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import pl.droidsonroids.gif.GifTexImage2D
import pl.droidsonroids.gif.InputSource
import pl.droidsonroids.gif.sample.opengl.GifTexImage2DProgram
import pl.droidsonroids.gif.sample.wallpaper.OffscreenEGLConnection
import java.util.concurrent.Executors

/**
 * Draws a GIF on the [SurfaceTexture] of a TextureView with OpenGL. Each surface is drawn on a thread of its own, as an
 * EGL context is current on one thread only.
 */
class GifSurfaceTextureDrawer(private val source: InputSource) {

    private var rendering: Rendering? = null

    fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        val renderContext = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val job = CoroutineScope(renderContext).launch {
            val gifTexImage2D = GifTexImage2D(source, null)
            gifTexImage2D.startDecoderThread()

            val gifTexImage2DProgram = GifTexImage2DProgram(gifTexImage2D)
            val eglConnection = OffscreenEGLConnection()
            try {
                eglConnection.initialize(surface)
                gifTexImage2DProgram.initialize()
                gifTexImage2DProgram.setDimensions(width, height)

                while (isActive) {
                    gifTexImage2DProgram.draw()
                    eglConnection.draw()
                    delay(gifTexImage2DProgram.currentFrameDuration.toLong())
                }
            } finally {
                gifTexImage2DProgram.destroy()
                eglConnection.destroy()
            }
        }
        rendering = Rendering(job, renderContext)
    }

    fun onSurfaceTextureDestroyed(surface: SurfaceTexture) {
        val rendering = rendering
        this.rendering = null
        // the surface can be released once nothing draws on it anymore
        CoroutineScope(Dispatchers.Default).launch {
            rendering?.job?.cancelAndJoin()
            rendering?.context?.close()
            surface.release()
        }
    }

    private class Rendering(val job: Job, val context: ExecutorCoroutineDispatcher)
}

package pl.droidsonroids.gif.sample

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.google.android.material.snackbar.Snackbar
import pl.droidsonroids.gif.GifTextureView
import pl.droidsonroids.gif.InputSource
import java.nio.ByteBuffer

class HttpFragment : Fragment(), View.OnClickListener {

    private var gifTextureView: GifTextureView? = null
    private val gifDownloader = GifDownloader(this)
    private var pendingErrorMessage: String? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        gifTextureView = inflater.inflate(R.layout.http, container, false) as GifTextureView
        gifDownloader.load()
        return gifTextureView
    }

    override fun onDestroy() {
        gifDownloader.destroy()
        super.onDestroy()
    }

    internal fun onGifDownloaded(buffer: ByteBuffer) =
        gifTextureView!!.setInputSource(InputSource.DirectByteBufferSource(buffer))

    internal fun onDownloadFailed(e: Exception) {
        val gifTextureView = gifTextureView ?: return
        gifTextureView.setOnClickListener(this@HttpFragment)
        if (!isAdded) {
            return
        }
        pendingErrorMessage = getString(R.string.gif_texture_view_loading_failed, e.message)
        showPendingError()
    }

    override fun onResume() {
        super.onResume()
        showPendingError()
    }

    /**
     * Shows the error once this page is on screen: an off-screen page of the pager is not in a window, so Snackbar finds
     * no parent for it.
     */
    private fun showPendingError() {
        val gifTextureView = gifTextureView ?: return
        val message = pendingErrorMessage ?: return
        if (!isResumed || !gifTextureView.isAttachedToWindow) {
            return
        }
        pendingErrorMessage = null
        Snackbar.make(gifTextureView, message, Snackbar.LENGTH_LONG).show()
    }

    override fun onClick(v: View) = gifDownloader.load()
}

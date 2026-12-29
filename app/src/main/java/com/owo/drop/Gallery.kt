package com.owo.drop

// THE GALLERY INSIDE THE PICKER (Round 2, 2026-12-29). Android's own photo picker, drawn right in DROP's Photos and Videos tabs:
// real thumbnails, albums and search, and NO photo permission (the way in for anyone who keeps DROP out of their photos; DROP's own grid is Picker.shotsTab).
// Android 14+ with a recent system module. Older phones keep the "Open gallery" card.
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.ext.SdkExtensions
import android.provider.MediaStore
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.photopicker.EmbeddedPhotoPickerClient
import android.widget.photopicker.EmbeddedPhotoPickerFeatureInfo
import android.widget.photopicker.EmbeddedPhotoPickerProviderFactory
import android.widget.photopicker.EmbeddedPhotoPickerSession

@android.annotation.SuppressLint("NewApi", "ViewConstructor")
class Gallery(c: Context, private val mime: String, private val picked: List<Uri>, private val onAdd: (List<Uri>) -> Unit,
              private val onRemove: (List<Uri>) -> Unit, private val onDone: () -> Unit, private val onFail: () -> Unit) : FrameLayout(c) {
    companion object {
        var off = false      // test hook: behave like an older phone
        var slow = 0L; var noNet = false   // test hooks: a slow line, or none
        var allCloud = false // test hook: treat every pick as one that lives only in Google Photos
        /** on this phone, or only in Google Photos? (Android's gallery shows both, and names the owner inside the address) */
        fun online(u: Uri) = allCloud || u.pathSegments.let { it.firstOrNull()?.startsWith("picker") == true && it.size > 3 && "com.android.providers.media.photopicker" !in it }
        fun shelf(c: Context) = java.io.File(c.cacheDir, "cloud")       // fetched ones wait here; emptied each time DROP starts
        fun works() = !off && Build.VERSION.SDK_INT >= 34 && try { SdkExtensions.getExtensionVersion(Build.VERSION_CODES.UPSIDE_DOWN_CAKE) >= 15 } catch (_: Throwable) { false }
    }
    private var session: EmbeddedPhotoPickerSession? = null
    private var asked = false; private var over = false
    private val wait = TextView(c).apply { text = "Opening your gallery…"; textSize = 14f; setTextColor(Pal.ink2); typeface = MED; gravity = Gravity.CENTER }
    private val sv = SurfaceView(c)
    /** Android never answered: don't leave the person looking at an empty tab */
    private val late = Runnable { if (session == null) fail("no answer") }

    init {
        addView(wait, LayoutParams(-1, -1))
        sv.setZOrderOnTop(true)          // touches go straight to the gallery
        addView(sv, LayoutParams(-1, -1))
        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) { session?.notifyVisibilityChanged(true) }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) { if (!asked) open(w, ht) else session?.notifyResized(w, ht) }
            override fun surfaceDestroyed(h: SurfaceHolder) { session?.notifyVisibilityChanged(false) }
        })
    }
    private fun fail(why: String) { if (over) return; if (BuildConfig.DEBUG) android.util.Log.i("OwoDrop", "gallery: $why"); close(); onFail() }

    private fun open(w: Int, h: Int) {
        asked = true; postDelayed(late, 10_000)
        try {
            val info = EmbeddedPhotoPickerFeatureInfo.Builder().setMimeTypes(listOf(mime)).setMaxSelectionLimit(MediaStore.getPickImagesMaxLimit())
                .setAccentColor(Pal.rust.toLong() and 0xFFFFFFFFL).setPreSelectedUris(picked)
                .setThemeNightMode(if (Pal.dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO).build()
            @Suppress("DEPRECATION")
            EmbeddedPhotoPickerProviderFactory.create(context).openSession(sv.hostToken!!, display.displayId, w, h, info, context.mainExecutor, object : EmbeddedPhotoPickerClient {
                override fun onSessionOpened(s: EmbeddedPhotoPickerSession) {
                    if (over) { s.close(); return }
                    session = s; removeCallbacks(late); wait.visibility = View.GONE
                    sv.setChildSurfacePackage(s.surfacePackage); s.notifyPhotoPickerExpanded(true)       // it has the whole tab: let it scroll
                    if (sv.width != w || sv.height != h) s.notifyResized(sv.width, sv.height)
                }
                override fun onSessionError(e: Throwable) = fail("$e")
                override fun onUriPermissionGranted(u: List<Uri>) { if (!over) onAdd(u) }
                override fun onUriPermissionRevoked(u: List<Uri>) { if (!over) onRemove(u) }
                override fun onSelectionComplete() { if (!over) onDone() }
            })
        } catch (e: Throwable) { fail("$e") }
    }
    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); session?.notifyConfigurationChanged(c) }
    /** takes the tick off again */
    fun untick(u: List<Uri>) { try { session?.requestRevokeUriPermission(u) } catch (_: Throwable) {} }
    /** leaving the tab. What was picked stays readable */
    fun close() { over = true; removeCallbacks(late); try { session?.close() } catch (_: Throwable) {}; session = null }
}

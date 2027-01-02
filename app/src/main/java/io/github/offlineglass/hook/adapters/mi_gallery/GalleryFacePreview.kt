package io.github.offlineglass.hook.adapters.mi_gallery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import io.github.offlineglass.config.ConfigContract
import io.github.offlineglass.config.GlasmioFace
import io.github.offlineglass.config.GlassConfig

/** Only the installed manager receives its own preview broadcasts. The
 * app_process host accepts a single fixed-size material update, no commands. */
internal class GalleryFacePreview(
    private val managerUid: Int,
    private val main: Handler,
    private val onFrame: (Long, GlasmioFace) -> Unit,
) : Binder() {
    fun extras() = Bundle().apply { putBinder(KEY, this@GalleryFacePreview) }

    private var latest = 0L
    private var pending: GlasmioFace? = null
    private val deliver = Runnable {
        val stamp: Long
        val face: GlasmioFace
        synchronized(this) {
            stamp = latest
            face = pending ?: return@Runnable
            pending = null
        }
        if (fresh(stamp)) onFrame(stamp, face)
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != IBinder.FIRST_CALL_TRANSACTION || flags and IBinder.FLAG_ONEWAY == 0 ||
            managerUid < Process.FIRST_APPLICATION_UID || Binder.getCallingUid() != managerUid ||
            data.dataAvail() != 8 + 5 * 4) return false
        val stamp = data.readLong()
        val face = GlasmioFace(data.readFloat(), data.readFloat(), data.readFloat(), data.readFloat(), data.readFloat())
        if (!fresh(stamp) || !face.valid()) return false
        synchronized(this) {
            if (stamp <= latest) return false
            latest = stamp
            if (pending == null) main.post(deliver)
            pending = face
        }
        return true
    }

    companion object {
        private const val KEY = "gallery_face_preview"
        private fun fresh(stamp: Long) = stamp > 0 && SystemClock.elapsedRealtimeNanos() - stamp in 0L..1_500_000_000L
        private fun GlasmioFace.valid() = transparency in 0f..100f && darkRollOff in 0f..100f &&
            diffusionFill in 0f..GlassConfig.MAX_GLASMIO_DIFFUSION_FILL && blendWeight in 0f..100f &&
            blurRadius in 0f..GlassConfig.MAX_GLASMIO_BLUR_RADIUS

        // Called on the manager main looper after the session's root check.
        private var active: Relay? = null
        fun connect(context: Context, extras: Bundle?) {
            val sink = extras?.getBinder(KEY)
            if (active?.sink === sink) return
            active?.close()
            if (sink == null) return
            val app = context.applicationContext
            val relay = Relay(app, sink)
            active = relay
            try {
                sink.linkToDeath(relay, 0)
                app.registerReceiver(relay, IntentFilter(ConfigContract.ACTION_GLASMIO_PREVIEW),
                    ConfigContract.CONFIG_SYNC_PERMISSION, null, Context.RECEIVER_NOT_EXPORTED)
            } catch (_: Exception) {
                // A missing preview channel must never interrupt the saved configuration.
                relay.close()
            }
        }
    }

    private class Relay(val app: Context, val sink: IBinder) : BroadcastReceiver(), IBinder.DeathRecipient {
        override fun binderDied() { Handler(Looper.getMainLooper()).post { close() } }
        fun close() {
            if (active !== this) return
            active = null
            runCatching { app.unregisterReceiver(this) }
            runCatching { sink.unlinkToDeath(this, 0) }
        }
        override fun onReceive(context: Context, intent: Intent) {
            if (active !== this || intent.action != ConfigContract.ACTION_GLASMIO_PREVIEW) return
            val stamp = intent.getLongExtra(ConfigContract.KEY_PREVIEW_TIME, 0L)
            if (!fresh(stamp)) return
            fun value(key: String) = intent.getFloatExtra(key, Float.NaN)
            val face = GlasmioFace(value(ConfigContract.KEY_GLASMIO_TRANSPARENCY),
                value(ConfigContract.KEY_GLASMIO_DIFFUSION_FILL), value(ConfigContract.KEY_GLASMIO_BLEND_WEIGHT),
                value(ConfigContract.KEY_GLASMIO_DARK_ROLL_OFF), value(ConfigContract.KEY_GLASMIO_BLUR_RADIUS))
            if (!face.valid()) return
            val data = Parcel.obtain(sink)
            try {
                data.writeLong(stamp)
                data.writeFloat(face.transparency)
                data.writeFloat(face.diffusionFill)
                data.writeFloat(face.blendWeight)
                data.writeFloat(face.darkRollOff)
                data.writeFloat(face.blurRadius)
                sink.transact(IBinder.FIRST_CALL_TRANSACTION, data, null, IBinder.FLAG_ONEWAY)
            } catch (_: android.os.DeadObjectException) {
                close()
            } catch (_: android.os.RemoteException) {
                // Drop a single transient update. The next preview replaces it.
            } finally { data.recycle() }
        }
    }
}

package com.moozu.boxshell

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.util.Log
import android.view.SurfaceHolder
import kotlin.math.pow

/**
 * Android 播放器：有媒体地址（曲目自带 mediaUrl 或地址模板）时用系统自带 MediaPlayer（不引 media3/ExoPlayer，APK 不增体积），
 * 没有地址或打开失败时退回 [PlaceholderDriver]（只计时，界面显示"正在播放：歌名 – 歌手"）。主线程调用。
 *
 * 原唱 / 伴唱：媒体有 2 条以上音轨时第 1 条当原唱、第 2 条当伴唱（selectTrack）；只有一条音轨时只回报状态。
 * 升降调：PlaybackParams.setPitch(2^(半音/12))。
 */
class AndroidDriver(
    private val config: () -> BoxConfig,
) : PlaybackDriver {
    private var placeholder = newPlaceholder()
    private var mp: MediaPlayer? = null
    private var mpPrepared = false
    private var useMedia = false
    private var mpFinished: String? = null
    private var currentId: String? = null
    private var paused = false
    private var vocal = ""
    private var pitch = 0
    private var holder: SurfaceHolder? = null

    /** 界面用：当前是否在播真实媒体 */
    val playingMedia: Boolean get() = useMedia

    fun setDisplay(h: SurfaceHolder?) {
        holder = h
        try {
            mp?.setDisplay(h)
        } catch (e: Exception) {
            Log.w(TAG, "setDisplay", e)
        }
    }

    override fun apply(action: PlayerAction) {
        if (action is PlayerAction.Start && placeholder.defaultDurationMs != config().placeholderSeconds * 1000L) {
            placeholder = newPlaceholder() // 设置里改了占位时长
        }
        placeholder.apply(action)
        when (action) {
            is PlayerAction.Start -> {
                release()
                currentId = action.entry.entryId; paused = action.paused; vocal = action.vocal; pitch = action.pitch
                mpFinished = null
                // 曲目自带 mediaUrl 优先，其次地址模板；都没有走占位画面（按曲目 durationSec 计时）
                val url = config().mediaFor(action.entry)
                if (url != null) open(url, action.entry.entryId)
            }
            PlayerAction.Stop -> { release(); currentId = null }
            PlayerAction.Pause -> { paused = true; mediaDo { if (it.isPlaying) it.pause() } }
            PlayerAction.Resume -> { paused = false; mediaDo { it.start() } }
            PlayerAction.Restart -> { paused = false; mpFinished = null; mediaDo { it.seekTo(0); it.start() } }
            is PlayerAction.SetVocal -> { vocal = action.vocal; mediaDo { selectVocal(it) } }
            is PlayerAction.SetPitch -> { pitch = action.pitch; mediaDo { applyPitch(it) } }
        }
    }

    private fun newPlaceholder() =
        PlaceholderDriver(config().placeholderSeconds * 1000L, durationOf = { config().placeholderMsFor(it) })

    private fun open(url: String, entryId: String) {
        val p = MediaPlayer()
        mp = p
        useMedia = true
        mpPrepared = false
        p.setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
        )
        p.setOnPreparedListener {
            if (mp !== it) return@setOnPreparedListener
            mpPrepared = true
            selectVocal(it)
            applyPitch(it)
            if (!paused) it.start()
        }
        p.setOnCompletionListener { if (mp === it) mpFinished = entryId }
        p.setOnErrorListener { mpIt, what, extra ->
            Log.w(TAG, "播放失败 $url what=$what extra=$extra，改用占位计时")
            if (mp === mpIt) fallback()
            true
        }
        try {
            p.setDataSource(url)
            holder?.let { p.setDisplay(it) }
            p.prepareAsync()
        } catch (e: Exception) {
            Log.w(TAG, "打不开 $url，改用占位计时", e)
            fallback()
        }
    }

    /** 媒体打不开：退回占位计时（占位从开唱时就在计时） */
    private fun fallback() {
        release()
    }

    private inline fun mediaDo(f: (MediaPlayer) -> Unit) {
        val p = mp ?: return
        if (!mpPrepared) return
        try {
            f(p)
        } catch (e: Exception) {
            Log.w(TAG, "播放控制失败", e)
        }
    }

    private fun selectVocal(p: MediaPlayer) {
        val audio = p.trackInfo.withIndex().filter { it.value.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO }
        if (audio.size < 2) return
        p.selectTrack(audio[if (vocal == "ORIGINAL") 0 else 1].index)
    }

    private fun applyPitch(p: MediaPlayer) {
        try {
            p.playbackParams = (p.playbackParams ?: PlaybackParams()).setPitch(2.0.pow(pitch / 12.0).toFloat())
            if (paused && p.isPlaying) p.pause()
        } catch (e: Exception) {
            Log.w(TAG, "升降调不支持", e)
        }
    }

    private fun release() {
        mp?.let {
            try {
                it.release()
            } catch (_: Exception) {
            }
        }
        mp = null
        useMedia = false
        mpPrepared = false
    }

    override fun takeFinished(): String? {
        if (useMedia) {
            return mpFinished?.also { mpFinished = null }
        }
        return placeholder.takeFinished()
    }

    override fun positionMs(): Long = if (useMedia) (if (mpPrepared) mp?.currentPosition?.toLong() ?: 0 else 0)
    else placeholder.positionMs()

    override fun durationMs(): Long = if (useMedia) (if (mpPrepared) mp?.duration?.toLong() ?: 0 else 0)
    else placeholder.durationMs()

    companion object {
        private const val TAG = "MoozuBox"
    }
}

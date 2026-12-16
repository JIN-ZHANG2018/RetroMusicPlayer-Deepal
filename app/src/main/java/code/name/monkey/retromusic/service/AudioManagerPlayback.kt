package code.name.monkey.retromusic.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.CallSuper
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.extensions.showToast
import code.name.monkey.retromusic.service.playback.Playback
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.util.PreferenceUtil.isAudioFocusEnabled

abstract class AudioManagerPlayback(val context: Context) : Playback {

    private val audioManager: AudioManager? = context.getSystemService()
    private var isPausedByTransientLossOfFocus = false

    /**
     * 当前是否处于「被压低」状态。
     *
     * 车机上导航播报走的是 `AUDIOFOCUS_LOSS_TRANSIENT`（要求我们让位），
     * 原逻辑是直接暂停——播报三秒、停三秒，再恢复，非常碎。
     * 打开「导航播报时压低音量」后改成降音量继续放，播报结束再抬起来。
     */
    private var isDucked = false

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * 压低后若迟迟等不到恢复事件，兜底把音量抬回来。
     *
     * 车机不一定像手机那样在导航播报结束后补发 `AUDIOFOCUS_GAIN`，
     * 没有这条兜底就可能一直卡在小声状态，用户只能杀进程。
     */
    private val restoreVolumeRunnable = Runnable {
        if (isDucked) {
            Log.i(TAG, "duck 超时未收到恢复事件，主动复位音量")
            isDucked = false
            setVolume(Volume.NORMAL)
        }
    }

    private fun duckLevel(): Float =
        PlaybackDuck.targetVolume(PreferenceUtil.duckOnNavigation, PreferenceUtil.duckLevel)

    /**
     * 压低音量。
     *
     * 只在真的在播时标记状态：暂停状态下收到 CAN_DUCK 不该把标志置上，
     * 否则下一次播放会莫名其妙一开头就是小声。
     */
    private fun duck() {
        if (!isPlaying) return
        isDucked = true
        setVolume(duckLevel())
        mainHandler.removeCallbacks(restoreVolumeRunnable)
        mainHandler.postDelayed(restoreVolumeRunnable, MAX_DUCK_MS)
    }

    private fun restoreVolume() {
        mainHandler.removeCallbacks(restoreVolumeRunnable)
        isDucked = false
        setVolume(Volume.NORMAL)
    }

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        // 车机的焦点事件和手机不完全一致（导航可能以「永久丢失」的形式下发），
        // 留一条日志，现场 logcat 就能确认到底收到的是哪一种，不用再猜。
        Log.i(
            TAG,
            "audioFocusChange=$focusChange duckEnabled=${PreferenceUtil.duckOnNavigation} " +
                    "isPlaying=$isPlaying isDucked=$isDucked"
        )
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (!isPlaying && isPausedByTransientLossOfFocus) {
                    start()
                    callbacks?.onPlayStateChanged()
                    isPausedByTransientLossOfFocus = false
                }
                restoreVolume()
            }

            AudioManager.AUDIOFOCUS_LOSS -> {
                if (PreferenceUtil.duckOnNavigation) {
                    // 车机导航播报常常被系统映射成「永久丢失焦点」。
                    // 旧逻辑在这个分支只把音量复位成正常值、也不暂停，
                    // 表现就是「开关打开了但音量完全没变」。这里压下去继续放。
                    duck()
                } else {
                    // 别人长期占用时也要先把音量复位，否则等它结束时我们会一直是小声
                    isDucked = false
                    if (!isAudioFocusEnabled) {
                        pause()
                        callbacks?.onPlayStateChanged()
                    }
                    setVolume(Volume.NORMAL)
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (PreferenceUtil.duckOnNavigation) {
                    // 导航播报：只让音量，不打断播放，HUD 歌词也不会断流
                    duck()
                } else {
                    // Lost focus for a short time, but we have to stop
                    // playback. We don't release the media playback because playback
                    // is likely to resume
                    val wasPlaying = isPlaying
                    pause()
                    callbacks?.onPlayStateChanged()
                    isPausedByTransientLossOfFocus = wasPlaying
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // Lost focus for a short time, but it's ok to keep playing
                // at an attenuated level
                duck()
            }
        }
    }
    private val audioFocusRequest: AudioFocusRequestCompat =
        AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
            .setOnAudioFocusChangeListener(audioFocusListener)
            .setAudioAttributes(
                AudioAttributesCompat.Builder()
                    // Fix provided by : Zak (github: @arrhenius975, mail: zakariatalukdar123@gmail.com)
                    // Definition and fix: Ensure correct audio routing for focus requests
                    .setUsage(AudioAttributesCompat.USAGE_MEDIA)
                    .setContentType(AudioAttributesCompat.CONTENT_TYPE_MUSIC)
                    .build()
            ).build()

    private val becomingNoisyReceiverIntentFilter =
        IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)

    private var becomingNoisyReceiverRegistered = false
    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != null
                && intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY
            ) {
                val serviceIntent = Intent(context, MusicService::class.java)
                serviceIntent.action = MusicService.ACTION_PAUSE
                context.startService(serviceIntent)
            }
        }
    }

    protected fun unregisterBecomingNoisyReceiver() {
        if (becomingNoisyReceiverRegistered) {
            context.unregisterReceiver(becomingNoisyReceiver)
            becomingNoisyReceiverRegistered = false
        }
    }

    protected fun registerBecomingNoisyReceiver() {
        if (!becomingNoisyReceiverRegistered) {
            ContextCompat.registerReceiver(
                context,
                becomingNoisyReceiver,
                becomingNoisyReceiverIntentFilter,
                ContextCompat.RECEIVER_EXPORTED
            )
            becomingNoisyReceiverRegistered = true
        }
    }

    protected fun requestFocus(): Boolean {
        return AudioManagerCompat.requestAudioFocus(
            audioManager!!,
            audioFocusRequest
        ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    protected fun abandonFocus() {
        AudioManagerCompat.abandonAudioFocusRequest(audioManager!!, audioFocusRequest)
    }

    @CallSuper
    override fun start(): Boolean {
        if (!requestFocus()) {
            context.showToast(R.string.audio_focus_denied)
        }
        registerBecomingNoisyReceiver()
        // 播放器实例是新建的，音量回到 1.0；若这会儿还在导航播报中（duck 状态未解除），
        // 必须把压低重新贴回去，否则一次切歌就把压低弄丢了
        if (isDucked) {
            setVolume(duckLevel())
        }
        return true
    }

    @CallSuper
    override fun stop() {
        mainHandler.removeCallbacks(restoreVolumeRunnable)
        abandonFocus()
        unregisterBecomingNoisyReceiver()
    }

    @CallSuper
    override fun pause(): Boolean {
        unregisterBecomingNoisyReceiver()
        return true
    }

    object Volume {
        /**
         * The volume we set the media player to when we lose audio focus, but are
         * allowed to reduce the volume instead of stopping playback.
         */
        const val DUCK = 0.2f

        /** The volume we set the media player when we have audio focus.  */
        const val NORMAL = 1.0f
    }

    private companion object {
        const val TAG = "AudioFocus"

        /** 压低状态的最长持续时间，超过就兜底恢复，避免卡在小声 */
        const val MAX_DUCK_MS = 90_000L
    }
}
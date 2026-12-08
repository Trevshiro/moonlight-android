package com.limelight.binding.audio;

import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.audiofx.AudioEffect;
import android.os.Build;
import android.os.SystemClock;

import com.limelight.LimeLog;
import com.limelight.nvstream.av.audio.AudioRenderer;
import com.limelight.nvstream.jni.MoonBridge;

public class AndroidAudioRenderer implements AudioRenderer {

    private final Context context;
    private final boolean enableAudioFx;

    private AudioTrack track;

    private final boolean diagnostics, bypassAudio, standardAudio;
    private final String labId = Integer.toHexString(System.identityHashCode(this));
    private long windowStartNs, lastCallbackNs, pendingSum, writeSumNs, writeMaxNs, callbackMaxNs;
    private int callbacks, writes, skipped, bypassed, pendingMax, slow5, slow10, slow20, shortWrites, errors;

    public AndroidAudioRenderer(Context context, boolean enableAudioFx) {
        this(context, enableAudioFx, false, false, false);
    }

    public AndroidAudioRenderer(Context context, boolean enableAudioFx, boolean diagnostics,
                                boolean bypassAudio, boolean standardAudio) {
        this.context = context;
        this.enableAudioFx = enableAudioFx;
        this.diagnostics = diagnostics;
        this.bypassAudio = bypassAudio;
        this.standardAudio = standardAudio;
    }

    private void lab(String message) {
        if (diagnostics) LimeLog.info("Prime Lab E04 audio[" + labId + "] " + message);
    }

    // Called only on the audio callback thread; cleanup runs after it has stopped.
    private void reportAudio(long now, boolean finalWindow) {
        if (!diagnostics || callbacks == 0) return;
        long elapsed = now - windowStartNs;
        if (!finalWindow && elapsed < 2000000000L) return;
        int underruns = -1;
        if (track != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try { underruns = track.getUnderrunCount(); }
            catch (RuntimeException ignored) {}
        }
        lab("windowMs=" + elapsed / 1000000 + " callbacks=" + callbacks +
                " writes=" + writes + " backlogSkips=" + skipped + " bypassed=" + bypassed +
                " pendingAvgMs=" + ((double) pendingSum / callbacks) + " pendingMaxMs=" + pendingMax +
                " writeAvgUs=" + (writes == 0 ? -1 : writeSumNs / writes / 1000) +
                " writeMaxUs=" + writeMaxNs / 1000 + " over5ms=" + slow5 +
                " over10ms=" + slow10 + " over20ms=" + slow20 +
                " shortWrites=" + shortWrites + " writeErrors=" + errors +
                " callbackMaxGapUs=" + callbackMaxNs / 1000 + " underrunsTotal=" + underruns);
        windowStartNs = now;
        callbacks = writes = skipped = bypassed = pendingMax = slow5 = slow10 = slow20 = shortWrites = errors = 0;
        pendingSum = writeSumNs = writeMaxNs = callbackMaxNs = 0;
    }

    private AudioTrack createAudioTrack(int channelConfig, int sampleRate, int bufferSize, boolean lowLatency) {
        AudioAttributes.Builder attributesBuilder = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME);
        AudioFormat format = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(channelConfig)
                .build();

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            // Use FLAG_LOW_LATENCY on L through N
            if (lowLatency) {
                attributesBuilder.setFlags(AudioAttributes.FLAG_LOW_LATENCY);
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            AudioTrack.Builder trackBuilder = new AudioTrack.Builder()
                    .setAudioFormat(format)
                    .setAudioAttributes(attributesBuilder.build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(bufferSize);

            // Use PERFORMANCE_MODE_LOW_LATENCY on O and later
            if (lowLatency) {
                trackBuilder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
            }

            return trackBuilder.build();
        }
        else {
            return new AudioTrack(attributesBuilder.build(),
                    format,
                    bufferSize,
                    AudioTrack.MODE_STREAM,
                    AudioManager.AUDIO_SESSION_ID_GENERATE);
        }
    }

    @Override
    public int setup(MoonBridge.AudioConfiguration audioConfiguration, int sampleRate, int samplesPerFrame) {
        lab("setup sampleRate=" + sampleRate + " samplesPerFrame=" + samplesPerFrame + " channels=" + audioConfiguration.channelCount + " bypass=" + bypassAudio + " standard=" + standardAudio);
        int channelConfig;
        int bytesPerFrame;

        switch (audioConfiguration.channelCount)
        {
            case 2:
                channelConfig = AudioFormat.CHANNEL_OUT_STEREO;
                break;
            case 4:
                channelConfig = AudioFormat.CHANNEL_OUT_QUAD;
                break;
            case 6:
                channelConfig = AudioFormat.CHANNEL_OUT_5POINT1;
                break;
            case 8:
                // AudioFormat.CHANNEL_OUT_7POINT1_SURROUND isn't available until Android 6.0,
                // yet the CHANNEL_OUT_SIDE_LEFT and CHANNEL_OUT_SIDE_RIGHT constants were added
                // in 5.0, so just hardcode the constant so we can work on Lollipop.
                channelConfig = 0x000018fc; // AudioFormat.CHANNEL_OUT_7POINT1_SURROUND
                break;
            default:
                LimeLog.severe("Decoder returned unhandled channel count");
                return -1;
        }

        LimeLog.info("Audio channel config: "+String.format("0x%X", channelConfig));

        bytesPerFrame = audioConfiguration.channelCount * samplesPerFrame * 2;
        if (bypassAudio) {
            LimeLog.info("Prime Lab E04: local audio output bypassed (no AudioTrack)");
            return 0;
        }

        // We're not supposed to request less than the minimum
        // buffer size for our buffer, but it appears that we can
        // do this on many devices and it lowers audio latency.
        // We'll try the small buffer size first and if it fails,
        // use the recommended larger buffer size.

        for (int i = 0; i < 4; i++) {
            boolean lowLatency;
            int bufferSize;

            // We will try:
            // 1) Small buffer, low latency mode
            // 2) Large buffer, low latency mode
            // 3) Small buffer, standard mode
            // 4) Large buffer, standard mode

            switch (i) {
                case 0:
                case 1:
                    lowLatency = true;
                    break;
                case 2:
                case 3:
                    lowLatency = false;
                    break;
                default:
                    // Unreachable
                    throw new IllegalStateException();
            }

            switch (i) {
                case 0:
                case 2:
                    bufferSize = bytesPerFrame * 2;
                    break;

                case 1:
                case 3:
                    // Try the larger buffer size
                    bufferSize = Math.max(AudioTrack.getMinBufferSize(sampleRate,
                            channelConfig,
                            AudioFormat.ENCODING_PCM_16BIT),
                            bytesPerFrame * 2);

                    // Round to next frame
                    bufferSize = (((bufferSize + (bytesPerFrame - 1)) / bytesPerFrame) * bytesPerFrame);
                    break;
                default:
                    // Unreachable
                    throw new IllegalStateException();
            }

            // Skip low latency options if hardware sample rate doesn't match the content
            if (AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC) != sampleRate && lowLatency) {
                continue;
            }

            // Skip low latency options when using audio effects, since low latency mode
            // precludes the use of the audio effect pipeline (as of Android 13).
            if ((enableAudioFx || standardAudio) && lowLatency) {
                continue;
            }

            try {
                lab("create attempt bufferBytes=" + bufferSize + " lowLatency=" + lowLatency);
                track = createAudioTrack(channelConfig, sampleRate, bufferSize, lowLatency);
                track.play();

                // Successfully created working AudioTrack. We're done here.
                LimeLog.info("Audio track configuration: "+bufferSize+" "+lowLatency);
                if (diagnostics) {
                    lab("created sessionId=" + track.getAudioSessionId() + " state=" + track.getState() + " playState=" + track.getPlayState());
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) lab("bufferFrames=" + track.getBufferSizeInFrames());
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) lab("performanceMode=" + track.getPerformanceMode());
                }
                break;
            } catch (Exception e) {
                // Try to release the AudioTrack if we got far enough
                e.printStackTrace();
                try {
                    if (track != null) {
                        track.release();
                        track = null;
                    }
                } catch (Exception ignored) {}
            }
        }

        if (track == null) {
            // Couldn't create any audio track for playback
            return -2;
        }

        return 0;
    }

    @Override
    public void playDecodedAudio(short[] audioData) {
        if (!diagnostics) {
            if (bypassAudio) return;
            if (MoonBridge.getPendingAudioDuration() < 40) {
                track.write(audioData, 0, audioData.length);
            } else {
                LimeLog.info("Too much pending audio data: " + MoonBridge.getPendingAudioDuration() +" ms");
            }
            return;
        }
        long now = SystemClock.elapsedRealtimeNanos();
        if (windowStartNs == 0) windowStartNs = now;
        if (lastCallbackNs != 0) callbackMaxNs = Math.max(callbackMaxNs, now - lastCallbackNs);
        lastCallbackNs = now;
        int pending = MoonBridge.getPendingAudioDuration();
        callbacks++;
        pendingSum += pending;
        pendingMax = Math.max(pendingMax, pending);
        if (bypassAudio) {
            bypassed++;
        } else if (pending < 40) {
            long begin = SystemClock.elapsedRealtimeNanos();
            int result = track.write(audioData, 0, audioData.length);
            long duration = SystemClock.elapsedRealtimeNanos() - begin;
            writes++;
            writeSumNs += duration;
            writeMaxNs = Math.max(writeMaxNs, duration);
            if (duration > 5000000L) slow5++;
            if (duration > 10000000L) slow10++;
            if (duration > 20000000L) slow20++;
            if (result < 0) errors++;
            else if (result != audioData.length) shortWrites++;
        } else {
            skipped++;
            LimeLog.info("Too much pending audio data: " + pending + " ms");
        }
        reportAudio(SystemClock.elapsedRealtimeNanos(), false);
    }

    @Override
    public void start() {
        lab("start");
        if (bypassAudio) return;
        if (enableAudioFx) {
            // Open an audio effect control session to allow equalizers to apply audio effects
            Intent i = new Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION);
            i.putExtra(AudioEffect.EXTRA_AUDIO_SESSION, track.getAudioSessionId());
            i.putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.getPackageName());
            i.putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_GAME);
            context.sendBroadcast(i);
        }
    }

    @Override
    public void stop() {
        lab("stop");
        if (bypassAudio) return;
        if (enableAudioFx) {
            // Close our audio effect control session when we're stopping
            Intent i = new Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION);
            i.putExtra(AudioEffect.EXTRA_AUDIO_SESSION, track.getAudioSessionId());
            i.putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.getPackageName());
            context.sendBroadcast(i);
        }
    }

    @Override
    public void cleanup() {
        reportAudio(SystemClock.elapsedRealtimeNanos(), true);
        lab("cleanup begin");
        if (bypassAudio) {
            lab("cleanup complete (bypass)");
            return;
        }
        // Preserve upstream pause/flush/release ordering.
        track.pause();
        lab("pause complete");
        track.flush();
        lab("flush complete");
        track.release();
        lab("release complete");
    }
}

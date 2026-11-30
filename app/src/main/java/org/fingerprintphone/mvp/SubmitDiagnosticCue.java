package org.fingerprintphone.mvp;

import android.content.Context;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Handler;
import android.os.Looper;

/** Emits the manual submission cue on the media stream at its existing volume. */
final class SubmitDiagnosticCue {
    private static final int TONE_MILLIS = 220;

    private SubmitDiagnosticCue() { }

    static boolean isAudible(Context context) {
        var audio = context.getSystemService(AudioManager.class);
        return audio != null && !audio.isStreamMute(AudioManager.STREAM_MUSIC)
                && audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0;
    }

    static boolean play() {
        ToneGenerator tone;
        try {
            tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 85);
        } catch (RuntimeException unavailable) {
            return false;
        }
        try {
            if (tone.startTone(ToneGenerator.TONE_DTMF_5, TONE_MILLIS)
                    && new Handler(Looper.getMainLooper()).postDelayed(tone::release, TONE_MILLIS + 200)) {
                return true;
            }
        } catch (RuntimeException unavailable) {
            // A failed cue leaves the timing window unmarked.
        }
        tone.release();
        return false;
    }
}

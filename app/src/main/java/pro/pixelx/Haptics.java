package pro.pixelx;

import android.content.Context;
import android.os.VibrationEffect;
import android.os.Vibrator;

/** Vibrations that say how a build or download ended, without looking at the screen. */
public final class Haptics {
    private Haptics() {}

    /** Two short taps. */
    public static void success(Context context) {
        play(context, new long[]{0, 30, 90, 45});
    }

    /** Three longer buzzes. */
    public static void failure(Context context) {
        play(context, new long[]{0, 90, 80, 90, 80, 90});
    }

    private static void play(Context context, long[] pattern) {
        if (!new Settings(context).vibration()) return;
        Vibrator vibrator = context.getSystemService(Vibrator.class);
        if (vibrator != null && vibrator.hasVibrator()) {
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1));
        }
    }
}

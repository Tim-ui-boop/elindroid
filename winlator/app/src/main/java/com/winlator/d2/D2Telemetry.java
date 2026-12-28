package com.winlator.d2;

/**
 * No-op telemetry shim so Winlator's ALSAClient compiles without Aptabase or D2Android telemetry.
 */
public final class D2Telemetry {
    private static volatile int audioState = -1;

    private D2Telemetry() {}

    public static void audioTrack(boolean ok) {
        if (ok) audioState = 1;
        else if (audioState < 0) audioState = 0;
    }

    public static int audioState() {
        return audioState;
    }
}

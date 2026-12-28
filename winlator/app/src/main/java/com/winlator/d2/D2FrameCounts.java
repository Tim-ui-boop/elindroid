package com.winlator.d2;

import java.util.concurrent.atomic.AtomicInteger;

public final class D2FrameCounts {
    public static final AtomicInteger overlayDraws = new AtomicInteger(), modStates = new AtomicInteger(),
        glFrames = new AtomicInteger(), glContent = new AtomicInteger(), glPointer = new AtomicInteger(),
        glPointerSkipped = new AtomicInteger(), glOther = new AtomicInteger(), glPaced = new AtomicInteger(),
        cursorUnchanged = new AtomicInteger();

    public static final long EVERY_MS = 60_000;
    private static long since = -1;

    private D2FrameCounts() {}

    public static synchronized String due(long nowMs) {
        if (since < 0) {
            since = nowMs;
            reset();
            return null;
        }
        if (nowMs - since < EVERY_MS) return null;
        String line = "rates: overlay " + rate(overlayDraws.getAndSet(0), nowMs - since)
            + "/s, gl frames " + rate(glFrames.getAndSet(0), nowMs - since)
            + "/s (content " + rate(glContent.getAndSet(0), nowMs - since)
            + "/s, pointer " + rate(glPointer.getAndSet(0), nowMs - since)
            + "/s, skipped " + rate(glPointerSkipped.getAndSet(0), nowMs - since)
            + "/s, other " + rate(glOther.getAndSet(0), nowMs - since)
            + "/s, paced " + rate(glPaced.getAndSet(0), nowMs - since)
            + "/s, same cursor " + rate(cursorUnchanged.getAndSet(0), nowMs - since) + "/s)";
        since = nowMs;
        return line;
    }

    public static boolean pointerFrame(boolean shown, boolean viewFollows) {
        if (shown || viewFollows) return true;
        glPointerSkipped.incrementAndGet();
        return false;
    }

    private static String rate(int count, long ms) {
        if (ms <= 0) return "0";
        long tenths = Math.round(count * 10000.0 / ms);
        return (tenths / 10) + "." + (tenths % 10);
    }

    private static void reset() {
        overlayDraws.set(0);
        modStates.set(0);
        glFrames.set(0);
        glContent.set(0);
        glPointer.set(0);
        glPointerSkipped.set(0);
        glOther.set(0);
        glPaced.set(0);
        cursorUnchanged.set(0);
    }

    public static synchronized void restart() {
        since = -1;
    }
}

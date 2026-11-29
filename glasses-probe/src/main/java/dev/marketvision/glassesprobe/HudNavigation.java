package dev.marketvision.glassesprobe;

import android.view.KeyEvent;

final class HudNavigation {
    private static final long SWIPE_GAP_MS = 200;
    private int previousDirection;
    private long lastKeyAt;

    static int direction(int key) {
        return switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> -1;
            case KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN -> 1;
            default -> 0;
        };
    }

    boolean step(int direction, int repeat, long eventTime) {
        // RV101 can emit both horizontal and vertical keys for a single temple swipe.
        boolean newSwipe = repeat == 0
            && (direction != previousDirection || eventTime - lastKeyAt >= SWIPE_GAP_MS);
        previousDirection = direction;
        lastKeyAt = eventTime;
        return newSwipe;
    }

    void reset() {
        previousDirection = 0;
    }
}

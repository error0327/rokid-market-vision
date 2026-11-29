package dev.marketvision.glassesprobe;

import android.view.KeyEvent;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HudNavigationTest {
    @Test
    public void aTempleSwipeWithTwoKeyCodesMovesOnce() {
        HudNavigation navigation = new HudNavigation();
        assertTrue(navigation.step(HudNavigation.direction(KeyEvent.KEYCODE_DPAD_RIGHT), 0, 1_000));
        assertFalse(navigation.step(HudNavigation.direction(KeyEvent.KEYCODE_DPAD_DOWN), 0, 1_025));
        assertTrue(navigation.step(HudNavigation.direction(KeyEvent.KEYCODE_DPAD_DOWN), 0, 1_230));
        assertFalse(navigation.step(HudNavigation.direction(KeyEvent.KEYCODE_DPAD_RIGHT), 0, 1_245));
    }

    @Test
    public void repeatedKeysCannotAdvanceEvenAfterTheHoldDelay() {
        HudNavigation navigation = new HudNavigation();
        assertTrue(navigation.step(-1, 0, 1_000));
        assertFalse(navigation.step(-1, 1, 1_500));
        assertFalse(navigation.step(-1, 2, 1_600));
        assertFalse(navigation.step(-1, 0, 1_650));
        assertTrue(navigation.step(-1, 0, 1_900));
    }

    @Test
    public void oppositeDirectionsAndNewTouchesCanAdvanceImmediately() {
        HudNavigation navigation = new HudNavigation();
        assertTrue(navigation.step(1, 0, 1_000));
        assertTrue(navigation.step(-1, 0, 1_020));
        navigation.reset();
        assertTrue(navigation.step(-1, 0, 1_040));
        assertEquals(0, HudNavigation.direction(KeyEvent.KEYCODE_ENTER));
    }
}

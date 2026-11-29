package dev.marketvision.glassesprobe;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

public final class RokidSetupEntryActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        startActivity(new Intent(this, CalibrationActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(CalibrationActivity.SHOW_PAIRING, true));
        finish();
    }
}

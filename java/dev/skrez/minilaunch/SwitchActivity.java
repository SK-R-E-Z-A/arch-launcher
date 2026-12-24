package dev.skrez.minilaunch;

import android.app.Activity;
import android.os.Bundle;

/**
 * Shows up as a normal app icon called "Switch Launcher" in BOTH launchers,
 * so you can jump to the Home-app picker from either side. Opens the picker
 * and immediately exits.
 */
public class SwitchActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        HomeActivity.openHomePicker(this);
        finish();
    }
}

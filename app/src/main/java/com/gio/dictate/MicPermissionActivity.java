package com.gio.dictate;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Toast;

/** Transparent screen that just shows the system microphone pop-up, then closes. */
public class MicPermissionActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            finish();
            return;
        }
        requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, 7);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (res.length == 0 || res[0] != PackageManager.PERMISSION_GRANTED)
            Toast.makeText(this, "Mic blocked. Settings, Apps, " + getString(R.string.app_name)
                    + ", Permissions, Microphone, Allow", Toast.LENGTH_LONG).show();
        else
            Toast.makeText(this, "Mic allowed. Tap Talk again", Toast.LENGTH_SHORT).show();
        finish();
    }
}

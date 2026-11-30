package org.fingerprintphone.mvp;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** Launcher entry that routes directly into the streamlined personal double-hop home screen. */
public final class MainActivity extends Activity {
    /** Redirect a dev.27 editor restored from Android's task list to a new environment draft. */
    public static final class PersonalRouteEditor extends Activity {
        @Override
        protected void onCreate(Bundle state) {
            super.onCreate(state);
            startActivity(new Intent(this, PersonalEnvironmentEditorActivity.class));
            finish();
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        startActivity(new Intent(this, PersonalRouteActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }
}

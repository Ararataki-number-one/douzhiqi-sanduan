package org.fingerprintphone.mvp;

import android.app.Activity;
import android.content.Intent;
import android.widget.Button;
import android.widget.LinearLayout;

/** The environment and its two independent resource libraries share one navigation model. */
final class PersonalNetworkNav {
    private PersonalNetworkNav() {}

    static void add(Activity activity, LinearLayout content, int current) {
        String[] labels = {"环境网络", "入口订阅", "固定出口"};
        LinearLayout bar = UiTheme.createSegmentedBar(activity, content, labels, current, new Button[labels.length], next -> {
            if (next == current) return;
            if (next == 0) {
                activity.startActivity(new Intent(activity, PersonalRouteActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            } else {
                activity.startActivity(next == 1 ? PersonalLibraryActivity.entriesIntent(activity)
                        : PersonalLibraryActivity.exitsIntent(activity));
                if (current != 0) activity.finish();
            }
        });
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) bar.getLayoutParams();
        lp.topMargin = 0;
        lp.bottomMargin = UiTheme.dp(activity, 12);
        bar.setLayoutParams(lp);
    }
}

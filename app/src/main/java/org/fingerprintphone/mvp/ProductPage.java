package org.fingerprintphone.mvp;

import android.app.Activity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Common native page surface for environment setup, detail, gate, private-space, and diagnostic flows. */
abstract class ProductPage extends Activity {
    static final int ACCENT = UiTheme.PRIMARY;
    static final int INK = UiTheme.INK;
    static final int MUTED = UiTheme.INK_SECONDARY;
    static final int WARNING = UiTheme.WARNING;

    final LinearLayout page(CharSequence title) {
        return page(title, null, true);
    }

    final LinearLayout page(CharSequence title, CharSequence subtitle, boolean showBack) {
        return UiTheme.scaffold(this, title, subtitle, showBack);
    }

    final LinearLayout card(LinearLayout content) {
        return UiTheme.card(this, content);
    }

    final LinearLayout accentCard(LinearLayout content) {
        return UiTheme.card(this, content, UiTheme.BORDER_ACCENT);
    }

    final LinearLayout inset(LinearLayout content) {
        return UiTheme.insetBox(this, content);
    }

    final TextView text(LinearLayout content, CharSequence value, float size, int color) {
        return UiTheme.text(this, content, value, size, color);
    }

    final Button action(LinearLayout content, CharSequence label, boolean primary, Runnable callback) {
        return UiTheme.button(this, content, label,
                primary ? UiTheme.ButtonStyle.PRIMARY : UiTheme.ButtonStyle.SECONDARY, callback);
    }

    final Button tonalAction(LinearLayout content, CharSequence label, Runnable callback) {
        return UiTheme.button(this, content, label, UiTheme.ButtonStyle.TONAL, callback);
    }

    final Button dangerAction(LinearLayout content, CharSequence label, Runnable callback) {
        return UiTheme.button(this, content, label, UiTheme.ButtonStyle.DANGER, callback);
    }

    final Button listAction(LinearLayout content, CharSequence label, Runnable callback) {
        return UiTheme.button(this, content, label, UiTheme.ButtonStyle.LIST_ROW, callback);
    }

    final Button externalAction(LinearLayout content, CharSequence label, Runnable callback) {
        return UiTheme.button(this, content, label, UiTheme.ButtonStyle.LIST_ROW_EXTERNAL, callback);
    }

    final Button dangerListAction(LinearLayout content, CharSequence label, Runnable callback) {
        return UiTheme.button(this, content, label, UiTheme.ButtonStyle.LIST_ROW_DANGER, callback);
    }

    final int dp(int size) {
        return UiTheme.dp(this, size);
    }
}

package org.fingerprintphone.mvp;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckedTextView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** A selection draft stays local to this dialog until the positive action. */
final class PersonalEntryPicker {
    private PersonalEntryPicker() { }

    static void show(Activity activity, List<ClashRoute.Node> nodes, ClashRoute saved, boolean imported,
                     Runnable importAgain, Consumer<ClashRoute.Node> confirm) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        show(activity, nodes, saved == null ? n -> false : saved::isSelectedEntry,
                saved != null && !saved.hasSavedEntryList() && !imported, imported ? null : importAgain, confirm);
    }

    static void showDraft(Activity activity, List<ClashRoute.Node> nodes, ClashRoute.Node chosen,
                          Consumer<ClashRoute.Node> confirm) {
        show(activity, nodes, n -> n.sameIdentity(chosen), false, null, confirm);
    }

    private static void show(Activity activity, List<ClashRoute.Node> nodes, Predicate<ClashRoute.Node> current,
                             boolean legacy, Runnable importAgain, Consumer<ClashRoute.Node> confirm) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        List<ClashRoute.Node> candidates = List.copyOf(nodes);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(UiTheme.dp(activity, 24), UiTheme.dp(activity, 6), UiTheme.dp(activity, 24), 0);
        content.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        content.setFocusableInTouchMode(true);
        if (legacy) {
            TextView warning = UiTheme.text(activity, content,
                    activity.getText(R.string.personal_entry_picker_legacy), 15, UiTheme.WARNING);
            warning.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }

        EditText search = new EditText(activity);
        search.setId(View.generateViewId());
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        search.setSaveEnabled(false);
        TextView searchLabel = UiTheme.text(activity, content, activity.getText(R.string.personal_entry_picker_search),
                14, UiTheme.INK_SECONDARY);
        searchLabel.setLabelFor(search.getId());
        UiTheme.addInput(activity, content, search);

        TextView status = UiTheme.text(activity, content, "", 14, UiTheme.INK_SECONDARY);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ListView list = new ListView(activity);
        list.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
        list.setSaveEnabled(false);
        int usableHeight = activity.getResources().getDisplayMetrics().heightPixels / 3;
        int listHeight = Math.min(UiTheme.dp(activity, 332), usableHeight);
        content.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight));

        List<Row> all = describeRows(activity, candidates, current);
        List<Row> visible = new ArrayList<>();
        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return visible.size(); }
            @Override public Row getItem(int position) { return visible.get(position); }
            @Override public long getItemId(int position) { return getItem(position).index(); }
            @Override public boolean hasStableIds() { return true; }

            @Override public View getView(int position, View recycled, ViewGroup parent) {
                CheckedTextView item = recycled instanceof CheckedTextView text ? text
                        : (CheckedTextView) LayoutInflater.from(activity)
                                .inflate(android.R.layout.simple_list_item_single_choice, parent, false);
                item.setSingleLine(false);
                item.setMinHeight(UiTheme.dp(activity, 52));
                item.setTextSize(16);
                item.setTextColor(UiTheme.ink(activity));
                item.setText(getItem(position).description());
                return item;
            }
        };
        list.setAdapter(adapter);

        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(R.string.personal_entry_picker_title)
                .setView(content)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.personal_entry_picker_confirm, null);
        if (importAgain != null) {
            builder.setNeutralButton(R.string.personal_entry_picker_import, (ignored, which) -> importAgain.run());
        }
        AlertDialog dialog = builder.create();
        Window window = dialog.getWindow();
        if (window != null) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);

        int[] selected = {-1};
        Runnable filter = () -> {
            String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            list.clearChoices();
            visible.clear();
            int checked = -1;
            for (Row row : all) {
                if (!row.searchKey().contains(query)) continue;
                if (row.index() == selected[0]) checked = visible.size();
                visible.add(row);
            }
            if (checked < 0) selected[0] = -1;
            adapter.notifyDataSetChanged();
            if (checked >= 0) list.setItemChecked(checked, true);
            status.setText(visible.isEmpty() ? activity.getString(R.string.personal_entry_picker_empty)
                    : activity.getString(R.string.personal_entry_picker_count, visible.size()));
            Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (positive != null) positive.setEnabled(selected[0] >= 0);
        };
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) { filter.run(); }
            @Override public void afterTextChanged(Editable text) { }
        });
        list.setOnItemClickListener((parent, item, position, id) -> {
            selected[0] = visible.get(position).index();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
        });
        dialog.setOnShowListener(ignored -> {
            UiTheme.tintDialogButtons(dialog);
            Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            positive.setEnabled(false);
            positive.setOnClickListener(view -> {
                int position = selected[0];
                if (position < 0 || position >= candidates.size()) return;
                dialog.dismiss();
                confirm.accept(candidates.get(position));
            });
        });
        filter.run();
        content.requestFocus();
        dialog.show();
    }

    private static List<Row> describeRows(Activity activity, List<ClashRoute.Node> nodes, Predicate<ClashRoute.Node> current) {
        Map<String, Integer> labelCounts = new HashMap<>();
        for (ClashRoute.Node node : nodes) labelCounts.merge(node.label(), 1, Integer::sum);
        List<Row> rows = new ArrayList<>(nodes.size());
        for (int index = 0; index < nodes.size(); index++) {
            ClashRoute.Node node = nodes.get(index);
            String label = node.label();
            String description = label;
            if (labelCounts.get(label) > 1) {
                description = activity.getString(R.string.personal_entry_picker_duplicate, label, node.endpointLabel(), index + 1);
            }
            if (current.test(node)) {
                description = activity.getString(R.string.personal_entry_picker_current, description);
            }
            rows.add(new Row(index, label.toLowerCase(Locale.ROOT), description));
        }
        return rows;
    }

    private record Row(int index, String searchKey, String description) { }
}

package com.kilon.avstorture.gestureprobe;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.AbsListView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;

/** Observes only ordinary MotionEvents delivered to this Activity. */
public final class GestureProbeActivity extends Activity {
    private static final int PURPLE = Color.rgb(70, 51, 110);
    private static final int TEAL = Color.rgb(11, 82, 79);

    private final TouchTrace trace = new TouchTrace();
    private Button press, overview, suggestions, reset;
    private CheckBox freeze;
    private ListView list;
    private TextView page, status, lines;
    private ScrollView traceScroll;
    private boolean traceGesture, renderPending, showSuggestions, frozen;
    private int target, clicks, holds, switches;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(8), dp(12), dp(8));
        root.setBackgroundColor(Color.rgb(248, 245, 252));
        LinearLayout heading = new LinearLayout(this);
        TextView title = new TextView(this);
        title.setText(R.string.probe_name);
        title.setTextSize(18);
        title.setTypeface(null, Typeface.BOLD);
        heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        reset = button(R.string.reset);
        heading.addView(reset, new LinearLayout.LayoutParams(-2, dp(46)));
        root.addView(heading);

        TextView config = new TextView(this);
        config.setText(getString(R.string.config, ViewConfiguration.getLongPressTimeout(),
                ViewConfiguration.get(this).getScaledTouchSlop()));
        LinearLayout settings = new LinearLayout(this);
        settings.setGravity(Gravity.CENTER_VERTICAL);
        settings.addView(config, new LinearLayout.LayoutParams(0, -2, 1));
        freeze = new CheckBox(this);
        freeze.setText(R.string.trace_freeze);
        settings.addView(freeze, new LinearLayout.LayoutParams(-2, -2));
        root.addView(settings);

        press = button(R.string.press_target);
        root.addView(press, new LinearLayout.LayoutParams(-1, dp(58)));
        press.setOnClickListener(v -> {
            clicks++;
            callback(R.string.click_callback);
            paintStatus();
        });
        press.setOnLongClickListener(v -> {
            holds++;
            callback(R.string.hold_callback);
            paintStatus();
            return true;
        });

        LinearLayout tabs = new LinearLayout(this);
        overview = button(R.string.overview);
        suggestions = button(R.string.suggestions);
        tabs.addView(overview, new LinearLayout.LayoutParams(0, dp(48), 1));
        tabs.addView(suggestions, new LinearLayout.LayoutParams(0, dp(48), 1));
        root.addView(tabs);
        overview.setOnClickListener(v -> select(false));
        suggestions.setOnClickListener(v -> select(true));

        page = new TextView(this);
        page.setGravity(Gravity.CENTER);
        page.setTextSize(16);
        page.setTextColor(Color.WHITE);
        root.addView(page, new LinearLayout.LayoutParams(-1, dp(48)));
        status = new TextView(this);
        root.addView(status, new LinearLayout.LayoutParams(-1, -2));

        list = new ListView(this);
        list.setContentDescription(getString(R.string.scroll_list));
        ArrayList<String> items = new ArrayList<>();
        for (int i = 1; i <= 100; i++) items.add(getString(R.string.row, i));
        list.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, items));
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int state) {
                int action = state == SCROLL_STATE_FLING ? R.string.scroll_fling
                        : state == SCROLL_STATE_TOUCH_SCROLL ? R.string.scroll_touch : R.string.scroll_idle;
                record(getString(R.string.scrolled, uptime(), getString(action), view.getFirstVisiblePosition() + 1));
            }
            @Override public void onScroll(AbsListView view, int first, int visible, int total) {}
        });
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 5));

        TextView logTitle = new TextView(this);
        logTitle.setText(R.string.log_hint);
        root.addView(logTitle);
        traceScroll = new ScrollView(this);
        traceScroll.setBackgroundColor(Color.WHITE);
        traceScroll.setContentDescription(getString(R.string.log_hint));
        lines = new TextView(this);
        lines.setTypeface(Typeface.MONOSPACE);
        lines.setTextSize(11);
        lines.setPadding(dp(5), dp(3), dp(5), dp(3));
        traceScroll.addView(lines);
        root.addView(traceScroll, new LinearLayout.LayoutParams(-1, 0, 4));
        reset.setOnClickListener(v -> reset());
        freeze.setOnCheckedChangeListener((view, checked) -> {
            frozen = checked;
            if (!checked) {
                paintStatus();
                paintTrace();
            }
        });
        setContentView(root);
        paintPage();
        paintStatus();
    }

    private Button button(int caption) {
        Button b = new Button(this);
        b.setText(caption);
        b.setAllCaps(false);
        return b;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private long uptime() { return SystemClock.uptimeMillis(); }
    private int selectedLabel() { return showSuggestions ? R.string.suggestions : R.string.overview; }

    private void paintPage() {
        overview.setSelected(!showSuggestions);
        suggestions.setSelected(showSuggestions);
        page.setText(showSuggestions ? R.string.shown_suggestions : R.string.shown_overview);
        page.setBackgroundColor(showSuggestions ? TEAL : PURPLE);
    }

    private void paintStatus() {
        if (!frozen) status.setText(getString(R.string.counts, clicks, holds, switches));
    }

    private void select(boolean next) {
        boolean same = showSuggestions == next;
        showSuggestions = next;
        if (!same) {
            switches++;
            paintPage();
            paintStatus();
        }
        record(getString(R.string.tab_callback, uptime(), getString(selectedLabel()),
                getString(same ? R.string.unchanged : R.string.switched)));
    }

    private void reset() {
        trace.reset();
        clicks = holds = switches = 0;
        showSuggestions = false;
        list.setSelection(0);
        paintPage();
        paintStatus();
        callback(R.string.reset_callback);
    }

    private void callback(int id) {
        record(getString(R.string.callback, uptime(), getString(id)));
    }

    private void record(String row) {
        trace.append(row);
        if (frozen || renderPending) return;
        renderPending = true;
        getWindow().getDecorView().postOnAnimation(() -> {
            renderPending = false;
            paintTrace();
        });
    }

    private void paintTrace() {
        if (frozen || lines == null) return;
        // Newest first: the trace need not move the independent scrolling list.
        ArrayList<String> recent = new ArrayList<>(trace.rows());
        Collections.reverse(recent);
        lines.setText(String.join("\n", recent));
    }

    private boolean inside(View view, float x, float y) {
        if (view == null || view.getWidth() == 0) return false;
        int[] where = new int[2];
        view.getLocationInWindow(where);
        return x >= where[0] && x < where[0] + view.getWidth()
                && y >= where[1] && y < where[1] + view.getHeight();
    }

    /** Log before ordinary dispatch so a synchronous click follows its actual UP. */
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (lines == null) return super.dispatchTouchEvent(event);
        int action = event.getActionMasked();
        int count = event.getPointerCount();
        if (action == MotionEvent.ACTION_DOWN) {
            float x = event.getX(), y = event.getY();
            traceGesture = !(inside(reset, x, y) || inside(freeze, x, y) || inside(traceScroll, x, y));
            if (traceGesture) {
                trace.start(event.getPointerId(0), event.getDownTime(), x, y);
                target = inside(press, x, y) ? R.string.press_target
                        : inside(overview, x, y) ? R.string.overview
                        : inside(suggestions, x, y) ? R.string.suggestions
                        : inside(list, x, y) ? R.string.scroll_list : R.string.other;
            }
        }
        if (traceGesture) {
            int ix = trace.primary() < 0 ? -1 : event.findPointerIndex(trace.primary());
            if (ix >= 0) {
                for (int h = 0; h < event.getHistorySize(); h++) {
                    trace.observe(event.getHistoricalX(ix, h), event.getHistoricalY(ix, h), true);
                }
                trace.observe(event.getX(ix), event.getY(ix), false);
            }
            if (action != MotionEvent.ACTION_MOVE || trace.move(event.getEventTime())) {
                int point = action == MotionEvent.ACTION_MOVE && ix >= 0 ? ix : event.getActionIndex();
                boolean hasPoint = point >= 0 && point < count;
                record(getString(R.string.raw_event, MotionEvent.actionToString(action), event.getDownTime(),
                        event.getEventTime(), uptime() - event.getEventTime(),
                        hasPoint ? event.getPointerId(point) : -1, count,
                        hasPoint ? event.getX(point) : Float.NaN, hasPoint ? event.getY(point) : Float.NaN,
                        getString(target)));
            }
            if (action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == trace.primary()) {
                trace.discardPrimary();
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                TouchTrace.Summary s = trace.end(event.getEventTime());
                if (s != null) record(getString(R.string.sequence_summary, s.duration, s.distance,
                        s.maxDx, s.maxDy, s.moves, s.history));
                traceGesture = false;
            }
        }
        return super.dispatchTouchEvent(event);
    }
}

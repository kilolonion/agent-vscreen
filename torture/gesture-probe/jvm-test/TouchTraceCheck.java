package com.kilon.avstorture.gestureprobe;

import java.util.List;

/** Host-side checks of the recorder only, not Android gesture dispatch. */
public final class TouchTraceCheck {
    public static void main(String[] args) {
        stationary();
        movement();
        bounded();
        reset();
        System.out.println("4 touch trace checks passed");
    }

    private static void stationary() {
        TouchTrace trace = new TouchTrace();
        trace.start(7, 1_000, 48, 64);
        trace.observe(48, 64, false);
        TouchTrace.Summary hold = trace.end(1_800);
        check(hold.duration == 800 && hold.distance == 0 && hold.moves == 0 && hold.history == 0,
                "stationary hold");
        check(trace.primary() == -1 && trace.end(1_900) == null, "sequence ends once");
        trace.start(3, 2_000, 24, 12);
        check(trace.primary() == 3 && trace.end(2_060).duration == 60, "fresh tap");
    }

    private static void movement() {
        TouchTrace trace = new TouchTrace();
        trace.start(4, 1_000, 10, 20);
        check(trace.move(1_001), "first MOVE row recorded");
        trace.observe(13, 24, true);
        trace.observe(12, 19, false);
        check(!trace.move(1_025), "closely spaced MOVE row suppressed");
        trace.observe(2, 20, true); // occurred between displayed rows
        check(trace.move(1_046), "later MOVE row recorded");
        trace.observe(10, 14, false);
        TouchTrace.Summary drag = trace.end(1_098);
        check(drag.moves == 3 && drag.history == 2, "suppressed rows still count");
        check(drag.distance == 8 && drag.maxDx == 8 && drag.maxDy == 6, "historical and current excursion");
    }

    private static void bounded() {
        TouchTrace trace = new TouchTrace();
        for (int i = 0; i < 36; i++) trace.append("row" + i);
        List<String> page = trace.rows();
        check(page.size() == 32 && page.getFirst().equals("row4") && page.getLast().equals("row35"),
                "only latest entries kept");
        trace.append("new");
        check(page.getFirst().equals("row4") && trace.rows().getFirst().equals("row5"), "snapshot detached");
        try {
            page.clear();
            throw new AssertionError("snapshot mutable");
        } catch (UnsupportedOperationException expected) {
            // Recorder owns its rows.
        }
    }

    private static void reset() {
        TouchTrace trace = new TouchTrace();
        trace.start(2, 100, 3, 4);
        trace.observe(6, 8, true);
        trace.discardPrimary();
        check(trace.primary() == -1, "pointer-up discards only primary");
        check(trace.end(140).distance == 5, "gesture summary retains observed excursion");
        trace.append("old");
        trace.start(1, 200, 3, 4);
        trace.reset();
        check(trace.primary() == -1 && trace.rows().isEmpty() && trace.end(250) == null, "reset in-progress trace");
        trace.start(5, 300, 7, 8);
        check(trace.move(301) && trace.end(310).distance == 0, "no movement or sampling state carried forward");
    }

    private static void check(boolean value, String description) {
        if (!value) throw new AssertionError(description);
    }
}

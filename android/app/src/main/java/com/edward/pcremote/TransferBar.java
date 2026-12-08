package com.edward.pcremote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * The slim progress strip shown at the top of every screen while a file is moving:
 * ⬇ name · 45.2 MB of 1.40 GB · 8.3 MB/s  ✕, with a thin progress line underneath.
 */
public final class TransferBar extends LinearLayout {
    private final TextView name, info, cancel;
    private final Line line;
    private int jobId = -1;
    private final Runnable update = this::refresh;

    public TransferBar(Context c) {
        super(c);
        setOrientation(VERTICAL);
        setBackgroundColor(Ui.BAR);

        LinearLayout row = Ui.hbox(c);
        int p = Ui.dp(c, 10);
        row.setPadding(p, Ui.dp(c, 3), Ui.dp(c, 2), Ui.dp(c, 3));

        name = Ui.text(c, "", 12, Ui.TEXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        row.addView(name, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));

        info = Ui.text(c, "", 12, Ui.MUTED);
        info.setSingleLine(true);
        info.setPadding(Ui.dp(c, 8), 0, 0, 0);
        row.addView(info, Ui.lp(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        cancel = Ui.text(c, "✕", 14, Ui.MUTED);
        cancel.setGravity(Gravity.CENTER);
        cancel.setContentDescription("Cancel transfer");
        cancel.setOnClickListener(v -> { Ui.haptic(v); if (jobId >= 0) Transfers.cancel(jobId); });
        row.addView(cancel, Ui.lp(Ui.dp(c, 34), Ui.dp(c, 22)));
        addView(row, Ui.lp(-1, -2));

        line = new Line(c);
        addView(line, Ui.lp(-1, Ui.dp(c, 3)));
        setVisibility(GONE);
    }

    public void attach() { Transfers.addListener(update); refresh(); }
    public void detach() { Transfers.removeListener(update); }

    private void refresh() {
        List<Transfers.Job> all = Transfers.active();
        if (all.isEmpty()) { jobId = -1; setVisibility(GONE); return; }
        Transfers.Job j = all.get(0);
        jobId = j.id;
        name.setText((j.upload ? "⬆ " : "⬇ ") + j.name);
        String more = all.size() > 1 ? "  ·  +" + (all.size() - 1) + " more" : "";
        info.setText(Transfers.progressText(j) + more);
        line.set(j.size > 0 ? j.done.get() / (float) j.size : 0f);
        setVisibility(VISIBLE);
    }

    /** The thin progress line. */
    private static final class Line extends View {
        private final Paint track = new Paint(), fill = new Paint();
        private float f;

        Line(Context c) {
            super(c);
            track.setColor(Ui.CARD2);
            fill.setColor(Ui.ACCENT);
        }

        void set(float v) { f = Math.max(0, Math.min(1, v)); invalidate(); }

        @Override protected void onDraw(Canvas c) {
            c.drawRect(0, 0, getWidth(), getHeight(), track);
            c.drawRect(0, 0, getWidth() * f, getHeight(), fill);
        }
    }
}

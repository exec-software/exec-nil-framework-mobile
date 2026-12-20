package software.exec.nilmobile;

import android.content.Context;
import android.view.MotionEvent;
import android.widget.ScrollView;

/** A scroll area inside a window: its children live in a column that scrolls. */
final class ScrollArea extends ScrollView {
    final Box content;
    /** An offset to apply once pending children are laid out, or -1. */
    private int pending = -1;

    ScrollArea(Context context) {
        super(context);
        content = new Box(context, Box.COLUMN);
        setFillViewport(true);
        setFocusable(false); // Its controls take focus; the area itself does not.
        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    int limit() { return Math.max(0, content.getHeight() - getHeight()); }

    void request(int offset) {
        pending = isLaidOut() && !isLayoutRequested() ? -1 : offset;
        show(offset);
    }

    /** ScrollView's own limit overflows for an offset near the largest integer. */
    private void show(int offset) { scrollTo(0, Math.min(offset, limit())); }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (pending >= 0) show(pending);
        pending = -1;
    }

    /** The window scrolls too. Keep a drag here while there is somewhere to go. */
    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN && limit() > 0)
            getParent().requestDisallowInterceptTouchEvent(true);
        return super.onInterceptTouchEvent(event);
    }
}

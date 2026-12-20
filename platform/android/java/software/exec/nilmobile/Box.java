package software.exec.nilmobile;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

/**
 * A row, column or grid. The framework's shared algorithm allocates each axis;
 * this class measures children and places them. Every child is measured once
 * for its natural width, once for its height at the final width, and once at
 * its final size, so the cost does not multiply with nesting.
 */
final class Box extends ViewGroup {
    static final int COLUMN = 1, ROW = 2, GRID = 3;

    static final class Slot extends MarginLayoutParams {
        int column, row, columns = 1, rows = 1;
        /** Null inherits the request of visible descendants. */
        Boolean horizontal, vertical;
        int x, y, width, height;
        /** Set by the program or a default, for views whose content gives no useful size. */
        int fixedWidth = -1, fixedHeight = -1;

        Slot() { super(WRAP_CONTENT, WRAP_CONTENT); }
        int sides() { return getMarginStart() + getMarginEnd(); }
        int ends() { return topMargin + bottomMargin; }
    }

    private final int kind;
    private int spacing;
    private int naturalWidth = -1, heightFor = -1, naturalHeight;

    Box(Context context, int kind) {
        super(context);
        this.kind = kind;
    }

    void setSpacing(int pixels) {
        spacing = pixels;
        requestLayout();
    }

    @Override public void requestLayout() {
        naturalWidth = heightFor = -1;
        super.requestLayout();
    }

    private static Slot slot(View view) { return (Slot) view.getLayoutParams(); }

    private static boolean expands(View view, boolean horizontal) {
        if (view.getVisibility() == GONE) return false;
        Boolean local = horizontal ? slot(view).horizontal : slot(view).vertical;
        if (local != null) return local;
        Box box = view instanceof Box direct ? direct : view instanceof ScrollArea area ? area.content : null;
        if (box != null)
            for (int i = 0; i < box.getChildCount(); i++)
                if (expands(box.getChildAt(i), horizontal)) return true;
        return false;
    }

    /** Arranges one axis and stores the result in each visible child's slot. */
    private int arrange(boolean horizontal, int available) {
        int count = 0;
        int[] items = new int[getChildCount() * 4];
        // Across a row or down a column's width there is one track, which
        // always fills the space, whether or not a child asked to expand.
        boolean cross = kind == (horizontal ? COLUMN : ROW);
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            Slot slot = slot(child);
            int at = count++ * 4;
            items[at] = kind == GRID ? (horizontal ? slot.column : slot.row) : cross ? 0 : count - 1;
            items[at + 1] = kind == GRID ? (horizontal ? slot.columns : slot.rows) : 1;
            items[at + 2] = horizontal ? slot.width : slot.height;
            items[at + 3] = cross || expands(child, horizontal) ? 1 : 0;
        }
        int[] placed = Ui.arrange(java.util.Arrays.copyOf(items, count * 4), spacing, available);
        if (available >= 0)
            for (int i = 0, next = 1; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                Slot slot = slot(child);
                if (horizontal) { slot.x = placed[next++]; slot.width = placed[next++]; }
                else { slot.y = placed[next++]; slot.height = placed[next++]; }
            }
        return placed[0];
    }

    private void measureWidths() {
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            int width;
            if (child instanceof Box box) width = box.naturalWidth();
            else if (child instanceof ScrollArea area)
                width = Math.max(area.content.naturalWidth(), slot(child).fixedWidth);
            else if (slot(child).fixedWidth >= 0) width = slot(child).fixedWidth;
            else {
                child.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED);
                width = child.getMeasuredWidth();
            }
            slot(child).width = width + slot(child).sides();
        }
    }

    int naturalWidth() {
        if (naturalWidth < 0) {
            measureWidths();
            naturalWidth = arrange(true, -1);
        }
        return naturalWidth;
    }

    /** Leaves every child's final width and natural height in its slot. */
    private int measureHeights(int width) {
        measureWidths();
        arrange(true, width);
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            Slot slot = slot(child);
            int inner = Math.max(0, slot.width - slot.sides());
            int height;
            if (child instanceof Box box) height = box.naturalHeight(inner);
            else if (slot.fixedHeight >= 0) {
                height = slot.fixedHeight;
                // A picture wider than the screen shrinks in proportion.
                if (child instanceof ImageView && inner < slot.fixedWidth)
                    height = Math.round(height * ((float) inner / slot.fixedWidth));
            }
            else {
                child.measure(exactly(inner), MeasureSpec.UNSPECIFIED);
                height = child.getMeasuredHeight();
            }
            slot.height = height + slot.ends();
        }
        return arrange(false, -1);
    }

    int naturalHeight(int width) {
        if (heightFor != width) {
            naturalHeight = measureHeights(width);
            heightFor = width;
        }
        return naturalHeight;
    }

    private static int exactly(int size) { return MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY); }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY ? MeasureSpec.getSize(widthSpec)
            : resolveSize(naturalWidth(), widthSpec);
        int height = resolveSize(naturalHeight(width), heightSpec);
        setMeasuredDimension(width, height);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        // Slots may hold another width's or height's result, so recompute both
        // axes for the size actually granted.
        measureHeights(right - left);
        arrange(false, bottom - top);
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            Slot slot = slot(child);
            int width = Math.max(0, slot.width - slot.sides()), height = Math.max(0, slot.height - slot.ends());
            child.measure(exactly(width), exactly(height));
            int x = slot.x + slot.getMarginStart(), y = slot.y + slot.topMargin;
            child.layout(x, y, x + width, y + height);
        }
    }

    @Override protected boolean checkLayoutParams(LayoutParams params) { return params instanceof Slot; }
    @Override protected LayoutParams generateDefaultLayoutParams() { return new Slot(); }
    @Override public boolean shouldDelayChildPressedState() { return false; }
}

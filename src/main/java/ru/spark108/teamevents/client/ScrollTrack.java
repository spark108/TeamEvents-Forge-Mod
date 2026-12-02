package ru.spark108.teamevents.client;

/** Maps an integer document offset to a draggable thumb within a viewport. */
final class ScrollTrack {
    final int top;
    final int bottom;
    final int thumbTop;
    final int thumbBottom;
    private final int maximum;
    private final int visible;
    private final int offset;
    private final int travel;

    static ScrollTrack create(int top, int bottom, int offset, int shown, int total) {
        if (shown <= 0 || shown >= total || bottom <= top + 1) return null;
        return new ScrollTrack(top, bottom, offset, shown, total);
    }

    private ScrollTrack(int top, int bottom, int offset, int shown, int total) {
        this.top = top;
        this.bottom = bottom;
        this.visible = shown;
        this.maximum = total - shown;
        this.offset = clamp(offset, maximum);
        int height = bottom - top;
        int thumb = Math.min(height - 1, Math.max(12, (int) ((long) height * shown / total)));
        travel = height - thumb;
        thumbTop = top + scale(this.offset, maximum, travel);
        thumbBottom = thumbTop + thumb;
    }

    boolean contains(int y) { return y >= top && y < bottom; }

    boolean onThumb(int y) { return y >= thumbTop && y < thumbBottom; }

    int pageAt(int y) {
        if (onThumb(y)) return offset;
        return (int) Math.max(0L, Math.min(maximum, (long) offset + (y < thumbTop ? -visible : visible)));
    }

    int dragTo(int y, int grab) {
        return scale(clamp(y - top - grab, travel), travel, maximum);
    }

    private static int scale(int value, int from, int to) {
        return (int) (((long) value * to + from / 2L) / from);
    }

    private static int clamp(int value, int max) {
        return Math.max(0, Math.min(value, max));
    }
}

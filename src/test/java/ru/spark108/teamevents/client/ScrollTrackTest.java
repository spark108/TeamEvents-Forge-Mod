package ru.spark108.teamevents.client;

import org.junit.Test;

import static org.junit.Assert.*;

public class ScrollTrackTest {
    @Test
    public void draggingRetainsTheGrabPointAndReachesBothEnds() {
        ScrollTrack track = ScrollTrack.create(10, 110, 30, 20, 100);
        assertNotNull(track);
        assertEquals(30, track.dragTo(track.thumbTop + 3, 3));
        assertEquals(0, track.dragTo(2, 3));
        assertEquals(80, track.dragTo(140, 3));
    }

    @Test
    public void trackClickMovesOneViewportAndClampsTheOffset() {
        ScrollTrack track = ScrollTrack.create(0, 100, 8, 20, 50);
        assertEquals(0, track.pageAt(0));
        assertEquals(8, track.pageAt(track.thumbTop));
        assertEquals(28, track.pageAt(99));
        ScrollTrack last = ScrollTrack.create(0, 100, 25, 20, 50);
        assertEquals(30, last.pageAt(99));
        assertNull(ScrollTrack.create(0, 100, 0, 12, 12));
    }
}

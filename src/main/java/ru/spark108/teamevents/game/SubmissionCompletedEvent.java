package ru.spark108.teamevents.game;

import cpw.mods.fml.common.eventhandler.Event;

import java.util.UUID;

/** Posted on the Forge event bus on the server thread after a new result is committed. */
public final class SubmissionCompletedEvent extends Event {
    public final UUID submitter;
    public final String challengeId;
    public final UUID submissionId;
    public final int place;

    public SubmissionCompletedEvent(UUID submitter, String challengeId, UUID submissionId, int place) {
        this.submitter = submitter;
        this.challengeId = challengeId;
        this.submissionId = submissionId;
        this.place = place;
    }
}

package uk.gov.hmcts.darts.audio.service.impl;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

final class MagistratesHearingEventSequenceValidator {

    private MagistratesHearingEventSequenceValidator() {
    }

    static List<AudioInterval> validate(List<HearingEvent> events) {
        List<AudioInterval> intervals = new ArrayList<>();
        OffsetDateTime intervalStartedAt = null;
        long startEventId = -1;
        State state = State.WAITING_FOR_START;

        for (HearingEvent event : events) {
            switch (event.eventName()) {
                case "Hearing started" -> {
                    if (state != State.WAITING_FOR_START) {
                        throw new IllegalStateException("Invalid event sequence");
                    }
                    intervalStartedAt = event.timestamp();
                    startEventId = event.eventId();
                    state = State.HEARING_IN_PROGRESS;
                }
                case "Hearing paused" -> {
                    if (state != State.HEARING_IN_PROGRESS) {
                        throw new IllegalStateException("Invalid event sequence");
                    }
                    intervals.add(new AudioInterval(startEventId, intervalStartedAt, event.timestamp()));
                    intervalStartedAt = null;
                    state = State.HEARING_PAUSED;
                }
                case "Hearing resumed" -> {
                    if (state != State.HEARING_PAUSED) {
                        throw new IllegalStateException("Invalid event sequence");
                    }
                    intervalStartedAt = event.timestamp();
                    state = State.HEARING_IN_PROGRESS;
                }
                case "Hearing ended" -> {
                    if (state != State.HEARING_IN_PROGRESS) {
                        throw new IllegalStateException("Invalid event sequence");
                    }
                    intervals.add(new AudioInterval(startEventId, intervalStartedAt, event.timestamp()));
                    intervalStartedAt = null;
                    state = State.WAITING_FOR_START;
                }
                default -> {
                    throw new IllegalStateException("Unexpected event name: " + event.eventName());
                }
            }
        }

        if (state != State.WAITING_FOR_START) {
            throw new IllegalStateException("Invalid event sequence");
        }
        return intervals;
    }

    record HearingEvent(long eventId, String eventName, OffsetDateTime timestamp) {
    }

    record AudioInterval(long startEventId, OffsetDateTime startsAt, OffsetDateTime endsAt) {
    }

    private enum State {
        WAITING_FOR_START,
        HEARING_IN_PROGRESS,
        HEARING_PAUSED
    }
}

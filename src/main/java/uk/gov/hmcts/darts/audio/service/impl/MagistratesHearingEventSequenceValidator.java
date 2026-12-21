package uk.gov.hmcts.darts.audio.service.impl;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

final class MagistratesHearingEventSequenceValidator {

    private static final String INVALID_EVENT_SEQUENCE = "Invalid event sequence";

    private MagistratesHearingEventSequenceValidator() {
    }

    static List<AudioInterval> validate(List<HearingEvent> events) {
        EventSequence eventSequence = new EventSequence();
        events.forEach(eventSequence::accept);
        return eventSequence.finish();
    }

    private static void throwInvalidSequence() {
        throw new IllegalStateException(INVALID_EVENT_SEQUENCE);
    }

    private static final class EventSequence {

        private final List<AudioInterval> intervals = new ArrayList<>();
        private State state = State.WAITING_FOR_START;
        private OffsetDateTime intervalStartedAt;
        private long startEventId = -1;

        private void accept(HearingEvent event) {
            switch (event.eventName()) {
                case "Hearing started" -> startHearing(event);
                case "Hearing paused" -> pauseHearing(event);
                case "Hearing resumed" -> resumeHearing(event);
                case "Hearing ended" -> endHearing(event);
                default -> throw new IllegalStateException("Unexpected event name: " + event.eventName());
            }
        }

        private void startHearing(HearingEvent event) {
            requireState(State.WAITING_FOR_START);
            intervalStartedAt = event.timestamp();
            startEventId = event.eventId();
            state = State.HEARING_IN_PROGRESS;
        }

        private void pauseHearing(HearingEvent event) {
            requireState(State.HEARING_IN_PROGRESS);
            intervals.add(new AudioInterval(startEventId, intervalStartedAt, event.timestamp()));
            state = State.HEARING_PAUSED;
        }

        private void resumeHearing(HearingEvent event) {
            requireState(State.HEARING_PAUSED);
            intervalStartedAt = event.timestamp();
            state = State.HEARING_IN_PROGRESS;
        }

        private void endHearing(HearingEvent event) {
            requireState(State.HEARING_IN_PROGRESS);
            intervals.add(new AudioInterval(startEventId, intervalStartedAt, event.timestamp()));
            state = State.WAITING_FOR_START;
        }

        private void requireState(State expectedState) {
            if (state != expectedState) {
                throwInvalidSequence();
            }
        }

        private List<AudioInterval> finish() {
            requireState(State.WAITING_FOR_START);
            return intervals;
        }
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

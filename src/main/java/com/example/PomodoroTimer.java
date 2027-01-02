package com.example;

public class PomodoroTimer {

    public enum Phase {
        WORK,
        REST
    }

    public enum State {
        IDLE,
        RUNNING,
        PAUSED
    }

    public static final int MIN_WORK_MINUTES = 1;
    public static final int MAX_WORK_MINUTES = 90;
    public static final int DEFAULT_WORK_MINUTES = 25;

    public static final int MIN_REST_MINUTES = 1;
    public static final int MAX_REST_MINUTES = 30;
    public static final int DEFAULT_REST_MINUTES = 5;

    private int workMinutes;
    private int restMinutes;
    private Phase phase;
    private State state;
    private int remainingSeconds;
    private int completedWorkSessions;

    public PomodoroTimer() {
        this(DEFAULT_WORK_MINUTES, DEFAULT_REST_MINUTES);
    }

    public PomodoroTimer(int workMinutes, int restMinutes) {
        this.workMinutes = clampWorkMinutes(workMinutes);
        this.restMinutes = clampRestMinutes(restMinutes);
        this.phase = Phase.WORK;
        this.state = State.IDLE;
        this.remainingSeconds = this.workMinutes * 60;
        this.completedWorkSessions = 0;
    }

    public int getWorkMinutes() {
        return workMinutes;
    }

    public void setWorkMinutes(int minutes) {
        this.workMinutes = clampWorkMinutes(minutes);
        if (state == State.IDLE && phase == Phase.WORK) {
            this.remainingSeconds = this.workMinutes * 60;
        }
    }

    public int getRestMinutes() {
        return restMinutes;
    }

    public void setRestMinutes(int minutes) {
        this.restMinutes = clampRestMinutes(minutes);
        if (state == State.IDLE && phase == Phase.REST) {
            this.remainingSeconds = this.restMinutes * 60;
        }
    }

    public Phase getPhase() {
        return phase;
    }

    public State getState() {
        return state;
    }

    public int getRemainingSeconds() {
        return remainingSeconds;
    }

    public int getCompletedWorkSessions() {
        return completedWorkSessions;
    }

    public int getCurrentPhaseTotalSeconds() {
        return (phase == Phase.WORK ? workMinutes : restMinutes) * 60;
    }

    public void start() {
        if (state == State.IDLE || state == State.PAUSED) {
            state = State.RUNNING;
        }
    }

    public void pause() {
        if (state == State.RUNNING) {
            state = State.PAUSED;
        }
    }

    public void toggleStartPause() {
        if (state == State.RUNNING) {
            pause();
        } else {
            start();
        }
    }

    public void reset() {
        state = State.IDLE;
        remainingSeconds = getCurrentPhaseTotalSeconds();
    }

    public void resetAll() {
        phase = Phase.WORK;
        state = State.IDLE;
        remainingSeconds = workMinutes * 60;
        completedWorkSessions = 0;
    }

    public void skipPhase() {
        phase = (phase == Phase.WORK) ? Phase.REST : Phase.WORK;
        state = State.IDLE;
        remainingSeconds = getCurrentPhaseTotalSeconds();
    }

    /**
     * Advances the timer by one second when running.
     *
     * @return true if the timer completed the current phase and transitioned to the next phase
     */
    public boolean tick() {
        if (state != State.RUNNING) {
            return false;
        }

        remainingSeconds--;
        if (remainingSeconds <= 0) {
            if (phase == Phase.WORK) {
                completedWorkSessions++;
                phase = Phase.REST;
            } else {
                phase = Phase.WORK;
            }
            remainingSeconds = getCurrentPhaseTotalSeconds();
            return true;
        }
        return false;
    }

    public double getProgress() {
        int total = getCurrentPhaseTotalSeconds();
        if (total <= 0) {
            return 0.0;
        }
        double elapsed = total - remainingSeconds;
        return Math.max(0.0, Math.min(1.0, elapsed / total));
    }

    public String formatRemainingTime() {
        int mins = Math.max(0, remainingSeconds) / 60;
        int secs = Math.max(0, remainingSeconds) % 60;
        return String.format("%02d:%02d", mins, secs);
    }

    private static int clampWorkMinutes(int minutes) {
        return Math.max(MIN_WORK_MINUTES, Math.min(MAX_WORK_MINUTES, minutes));
    }

    private static int clampRestMinutes(int minutes) {
        return Math.max(MIN_REST_MINUTES, Math.min(MAX_REST_MINUTES, minutes));
    }
}

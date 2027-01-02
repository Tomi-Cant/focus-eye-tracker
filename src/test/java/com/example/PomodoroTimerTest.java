package com.example;

import org.junit.Test;

import static org.junit.Assert.*;

public class PomodoroTimerTest {

    @Test
    public void defaultsTo25WorkAnd5RestInIdleWorkPhase() {
        PomodoroTimer timer = new PomodoroTimer();
        assertEquals(25, timer.getWorkMinutes());
        assertEquals(5, timer.getRestMinutes());
        assertEquals(PomodoroTimer.Phase.WORK, timer.getPhase());
        assertEquals(PomodoroTimer.State.IDLE, timer.getState());
        assertEquals(25 * 60, timer.getRemainingSeconds());
        assertEquals("25:00", timer.formatRemainingTime());
        assertEquals(0, timer.getCompletedWorkSessions());
        assertEquals(0.0, timer.getProgress(), 0.0001);
    }

    @Test
    public void slidersUpdateRemainingTimeWhenIdleInMatchingPhase() {
        PomodoroTimer timer = new PomodoroTimer();
        timer.setWorkMinutes(40);
        assertEquals(40, timer.getWorkMinutes());
        assertEquals(40 * 60, timer.getRemainingSeconds());
        assertEquals("40:00", timer.formatRemainingTime());

        // Changing rest while in WORK phase does not overwrite WORK remaining seconds
        timer.setRestMinutes(10);
        assertEquals(10, timer.getRestMinutes());
        assertEquals(40 * 60, timer.getRemainingSeconds());

        // Switching to REST uses updated restMinutes
        timer.skipPhase();
        assertEquals(PomodoroTimer.Phase.REST, timer.getPhase());
        assertEquals(10 * 60, timer.getRemainingSeconds());
        assertEquals("10:00", timer.formatRemainingTime());

        // Changing rest while IDLE in REST phase updates remaining seconds
        timer.setRestMinutes(15);
        assertEquals(15 * 60, timer.getRemainingSeconds());
    }

    @Test
    public void clampsOutOfRangeDurations() {
        PomodoroTimer timer = new PomodoroTimer(0, 100);
        assertEquals(PomodoroTimer.MIN_WORK_MINUTES, timer.getWorkMinutes());
        assertEquals(PomodoroTimer.MAX_REST_MINUTES, timer.getRestMinutes());

        timer.setWorkMinutes(200);
        timer.setRestMinutes(-5);
        assertEquals(PomodoroTimer.MAX_WORK_MINUTES, timer.getWorkMinutes());
        assertEquals(PomodoroTimer.MIN_REST_MINUTES, timer.getRestMinutes());
    }

    @Test
    public void changingWorkMinutesWhileRunningDoesNotResetActiveCountdown() {
        PomodoroTimer timer = new PomodoroTimer(10, 5);
        timer.start();
        timer.tick();
        assertEquals(10 * 60 - 1, timer.getRemainingSeconds());

        timer.setWorkMinutes(30);
        assertEquals(30, timer.getWorkMinutes());
        assertEquals(10 * 60 - 1, timer.getRemainingSeconds());
    }

    @Test
    public void transitionsFromWorkToRestAndBackToWork() {
        PomodoroTimer timer = new PomodoroTimer(1, 1);
        timer.start();

        for (int i = 0; i < 59; i++) {
            assertFalse(timer.tick());
            assertEquals(PomodoroTimer.Phase.WORK, timer.getPhase());
        }

        // 60th tick completes WORK and transitions to REST
        assertTrue(timer.tick());
        assertEquals(PomodoroTimer.Phase.REST, timer.getPhase());
        assertEquals(1, timer.getCompletedWorkSessions());
        assertEquals(60, timer.getRemainingSeconds());
        assertEquals(PomodoroTimer.State.RUNNING, timer.getState());

        // Complete REST phase
        for (int i = 0; i < 59; i++) {
            assertFalse(timer.tick());
        }
        assertTrue(timer.tick());
        assertEquals(PomodoroTimer.Phase.WORK, timer.getPhase());
        assertEquals(1, timer.getCompletedWorkSessions());
        assertEquals(60, timer.getRemainingSeconds());
    }

    @Test
    public void pauseResumeAndResetBehavior() {
        PomodoroTimer timer = new PomodoroTimer(25, 5);
        assertFalse(timer.tick()); // idle does not tick

        timer.toggleStartPause();
        assertEquals(PomodoroTimer.State.RUNNING, timer.getState());
        timer.tick();
        assertEquals(25 * 60 - 1, timer.getRemainingSeconds());

        timer.toggleStartPause();
        assertEquals(PomodoroTimer.State.PAUSED, timer.getState());
        assertFalse(timer.tick()); // paused does not tick
        assertEquals(25 * 60 - 1, timer.getRemainingSeconds());

        timer.reset();
        assertEquals(PomodoroTimer.State.IDLE, timer.getState());
        assertEquals(25 * 60, timer.getRemainingSeconds());
    }

    @Test
    public void progressCalculatesFractionElapsed() {
        PomodoroTimer timer = new PomodoroTimer(1, 1);
        assertEquals(0.0, timer.getProgress(), 0.0001);
        timer.start();
        for (int i = 0; i < 30; i++) {
            timer.tick();
        }
        assertEquals(0.5, timer.getProgress(), 0.0001);
    }
}

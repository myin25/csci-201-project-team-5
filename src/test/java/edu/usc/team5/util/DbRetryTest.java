package edu.usc.team5.util;

import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The deadlock retry around bids and auction closing, without a database. */
class DbRetryTest {

    @Test
    void recognisesDeadlocksFromBothDatabases() {
        assertTrue(Db.isRetryable(new SQLException("deadlock detected", "40P01")));
        assertTrue(Db.isRetryable(new SQLException("could not serialize access", "40001")));
        assertTrue(Db.isRetryable(new SQLException("Deadlock found", "40001", 1213)));
        assertTrue(Db.isRetryable(new SQLException("Deadlock found", null, 1213)));
        assertTrue(Db.isRetryable(new RuntimeException(new SQLException("wrapped", "40P01"))));
    }

    @Test
    void doesNotRetryOrdinaryErrors() {
        assertFalse(Db.isRetryable(new SQLException("duplicate key", "23505")));
        assertFalse(Db.isRetryable(new SQLException("no state")));
        assertFalse(Db.isRetryable(new IllegalStateException("not SQL")));
    }

    @Test
    void runsAgainAfterADeadlock() throws SQLException {
        AtomicInteger calls = new AtomicInteger();
        String result = Db.retryOnConflict(() -> {
            if (calls.incrementAndGet() == 1) {
                throw new SQLException("deadlock detected", "40P01");
            }
            return "committed";
        });
        assertEquals("committed", result);
        assertEquals(2, calls.get());
    }

    @Test
    void givesUpAfterTheLastAttempt() {
        AtomicInteger calls = new AtomicInteger();
        SQLException deadlock = new SQLException("deadlock detected", "40P01");
        SQLException thrown = assertThrows(SQLException.class, () -> Db.retryOnConflict(() -> {
            calls.incrementAndGet();
            throw deadlock;
        }));
        assertSame(deadlock, thrown);
        assertEquals(Db.MAX_ATTEMPTS, calls.get());
    }

    @Test
    void ordinaryErrorsFailOnTheFirstTry() {
        AtomicInteger calls = new AtomicInteger();
        assertThrows(SQLException.class, () -> Db.retryOnConflict(() -> {
            calls.incrementAndGet();
            throw new SQLException("duplicate key", "23505");
        }));
        assertEquals(1, calls.get());
    }
}

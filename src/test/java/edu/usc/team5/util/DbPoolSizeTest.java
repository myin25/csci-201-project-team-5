package edu.usc.team5.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DbPoolSizeTest {

    @Test
    void usesTheConfiguredSize() {
        assertEquals(3, Db.poolSize("3"));
        assertEquals(3, Db.poolSize(" 3 "));
    }

    @Test
    void fallsBackToTenWhenMissingOrInvalid() {
        assertEquals(10, Db.poolSize(null));
        assertEquals(10, Db.poolSize(""));
        assertEquals(10, Db.poolSize("abc"));
        assertEquals(10, Db.poolSize("0"));
        assertEquals(10, Db.poolSize("-2"));
    }
}

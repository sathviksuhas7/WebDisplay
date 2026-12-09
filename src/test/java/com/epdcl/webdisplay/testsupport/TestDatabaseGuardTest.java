package com.epdcl.webdisplay.testsupport;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TestDatabaseGuardTest {

    @Test
    void readsTheDatabaseNameWithAndWithoutOptions() {
        assertEquals("webdisplay_test", TestDatabaseGuard.databaseName("jdbc:mysql://localhost:3306/webdisplay_test"));
        assertEquals("webdisplay_test", TestDatabaseGuard.databaseName("jdbc:mysql://localhost:3306/webdisplay_test?useSSL=false&x=1"));
        assertEquals("webdisplay_db", TestDatabaseGuard.databaseName("jdbc:mysql://127.0.0.1/webdisplay_db?a=b"));
        assertNull(TestDatabaseGuard.databaseName("jdbc:mysql://localhost:3306/"));
        assertNull(TestDatabaseGuard.databaseName(null));
        assertFalse("webdisplay_test_backup".endsWith("_test"));
    }

    @Test
    void finalConnectionPoolIsCheckedToo() {
        var check = new TestDataSourceGuard.Check();
        var real = new com.zaxxer.hikari.HikariDataSource();
        real.setJdbcUrl("jdbc:mysql://localhost:3306/webdisplay_db?useSSL=false");
        assertThrows(IllegalStateException.class, () -> check.postProcessAfterInitialization(real, "dataSource"));
        var test = new com.zaxxer.hikari.HikariDataSource();
        test.setJdbcUrl("jdbc:mysql://localhost:3306/webdisplay_test?useSSL=false");
        assertSame(test, check.postProcessAfterInitialization(test, "dataSource"));
        assertEquals("not a data source", check.postProcessAfterInitialization("not a data source", "x"));
    }
}

package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AuthManagerTest {
    @Test
    public void correctPinReturnsUsableBearerAndRotationInvalidatesIt() {
        MutableClock clock = new MutableClock();
        AuthManager auth = new AuthManager(clock);

        AuthManager.PairResult result = auth.pair("123456", "123456", "192.168.1.20");

        assertEquals(AuthManager.PairStatus.OK, result.status);
        assertTrue(auth.isAuthorized("Bearer " + result.token));
        auth.invalidateAll();
        assertFalse(auth.isAuthorized("Bearer " + result.token));
    }

    @Test
    public void fifthFailureBlocksSourceIp() {
        MutableClock clock = new MutableClock();
        AuthManager auth = new AuthManager(clock);
        for (int index = 0; index < 5; index++) {
            assertEquals(
                    AuthManager.PairStatus.INVALID_PIN,
                    auth.pair("000000", "123456", "192.168.1.20").status);
        }
        assertEquals(
                AuthManager.PairStatus.BLOCKED,
                auth.pair("123456", "123456", "192.168.1.20").status);
    }

    @Test
    public void tokenExpiresAfterEightHours() {
        MutableClock clock = new MutableClock();
        AuthManager auth = new AuthManager(clock);
        AuthManager.PairResult result = auth.pair("123456", "123456", "ip");
        clock.now = result.expiresAt;
        assertFalse(auth.isAuthorized("Bearer " + result.token));
    }

    private static final class MutableClock implements AuthManager.Clock {
        private long now = 1_000L;

        @Override
        public long nowMillis() {
            return now;
        }
    }
}

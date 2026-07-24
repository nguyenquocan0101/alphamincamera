package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * Phase 01 contract tests.  SysRobotSerialProvider must accept an injected
 * reader in JVM tests and use SysApi.get().readRobotSid() in production.
 */
public class RobotSerialProviderTest {
    @Test
    public void readsNonBlankSidFromInjectedSysApiReader() {
        SysRobotSerialProvider provider = new SysRobotSerialProvider(
                () -> "010058YUD18082406465");

        assertEquals("010058YUD18082406465", provider.readSerial());
    }

    @Test
    public void blankSidFailsClosed() {
        SysRobotSerialProvider provider = new SysRobotSerialProvider(() -> "  \n");

        assertNull(provider.readSerial());
    }

    @Test
    public void sysApiExceptionFailsClosed() {
        SysRobotSerialProvider provider = new SysRobotSerialProvider(() -> {
            throw new IllegalStateException("SDK unavailable");
        });

        assertNull(provider.readSerial());
    }
}

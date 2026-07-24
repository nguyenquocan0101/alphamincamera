package com.ubtrobot.mini.sdkdemo.lan;

import com.ubtrobot.sys.SysApi;

/** Reads the production serial from the same vendor API as the legacy client. */
public final class SysRobotSerialProvider implements RobotSerialProvider {
    public interface SysApiReader {
        String readRobotSid();
    }

    private final SysApiReader reader;

    public SysRobotSerialProvider() {
        this(() -> SysApi.get().readRobotSid());
    }

    public SysRobotSerialProvider(SysApiReader reader) {
        if (reader == null) {
            throw new IllegalArgumentException("reader is required");
        }
        this.reader = reader;
    }

    @Override
    public String readSerial() {
        try {
            String serial = reader.readRobotSid();
            if (serial == null) {
                return null;
            }
            serial = serial.trim();
            return serial.isEmpty() ? null : serial;
        } catch (RuntimeException error) {
            return null;
        }
    }
}

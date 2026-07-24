package com.ubtrobot.mini.sdkdemo.lan;

/** Supplies the robot serial used to bind the outbound relay route. */
public interface RobotSerialProvider {
    String readSerial();
}

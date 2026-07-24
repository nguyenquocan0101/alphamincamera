package com.ubtrobot.mini.sdkdemo.lan;

interface MovementBatchPort {
    ActionExMovementAdapter.LaunchResult startOneStep(
            MovementDirection direction,
            ActionExMovementAdapter.TerminalCallback terminalCallback);

    void stop(MovementDirection direction);
}

package com.ubtrobot.mini.sdkdemo.lan;

final class PublisherCommand {
    enum Action {
        START,
        STOP
    }

    private final String token;
    private final long generation;
    private final String robotSerial;
    private final Action action;

    PublisherCommand(String token, long generation, String robotSerial, Action action) {
        if (token == null || token.trim().isEmpty()) {
            throw new IllegalArgumentException("command token is required");
        }
        if (generation < 1L) {
            throw new IllegalArgumentException("command generation must be positive");
        }
        if (robotSerial == null || robotSerial.trim().isEmpty()) {
            throw new IllegalArgumentException("robot serial is required");
        }
        if (action == null) {
            throw new IllegalArgumentException("command action is required");
        }
        this.token = token.trim();
        this.generation = generation;
        this.robotSerial = robotSerial.trim();
        this.action = action;
    }

    String token() {
        return token;
    }

    long generation() {
        return generation;
    }

    String robotSerial() {
        return robotSerial;
    }

    Action action() {
        return action;
    }
}

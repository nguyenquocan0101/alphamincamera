"""Upload this file to CyberPi with mBlock 5 in Upload mode."""

import cyberpi
import mbot2
import network
import socket
import time


# Leave these empty when CyberPi already remembers the Wi-Fi configured in
# mBlock. If it does not reconnect after upload, fill both values locally.
WIFI_SSID = ""
WIFI_PASSWORD = ""
PORT = 8766
DEADMAN_MS = 500


def show(message):
    cyberpi.display.clear()
    cyberpi.display.show_label(message, 12, 0, 0, 0)


def stop():
    mbot2.drive_speed(0, 0)


def move(direction, speed):
    if direction == "forward":
        mbot2.drive_speed(speed, -speed)
    elif direction == "backward":
        mbot2.drive_speed(-speed, speed)
    elif direction == "left":
        mbot2.drive_speed(-speed, -speed)
    elif direction == "right":
        mbot2.drive_speed(speed, speed)
    else:
        raise ValueError("invalid direction")


def connect_wifi():
    wlan = network.WLAN(network.STA_IF)
    wlan.active(True)
    if not wlan.isconnected() and WIFI_SSID:
        wlan.connect(WIFI_SSID, WIFI_PASSWORD)
    for _ in range(60):
        ip = wlan.ifconfig()[0]
        if wlan.isconnected() and ip != "0.0.0.0":
            return ip
        show("Connecting WiFi...")
        time.sleep(0.5)
    raise RuntimeError("WiFi failed")


def run():
    ip = connect_wifi()
    address = socket.getaddrinfo("0.0.0.0", PORT)[0][-1]
    server = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    server.bind(address)
    server.settimeout(0.1)
    show("UDP {}:{}".format(ip, PORT))

    moving = False
    last_move = time.ticks_ms()
    while True:
        packet = None
        try:
            packet, sender = server.recvfrom(128)
        except OSError:
            pass

        if packet:
            parts = packet.decode().strip().split()
            if parts and parts[0] == "PING":
                server.sendto(b"OK", sender)
            elif parts and parts[0] == "STOP":
                stop()
                moving = False
            elif parts and parts[0] == "MOVE" and len(parts) == 3:
                speed = max(20, min(100, int(parts[2])))
                move(parts[1], speed)
                moving = True
                last_move = time.ticks_ms()

        if moving and time.ticks_diff(time.ticks_ms(), last_move) > DEADMAN_MS:
            stop()
            moving = False


try:
    run()
except Exception as error:
    stop()
    show("Error: {}".format(error))

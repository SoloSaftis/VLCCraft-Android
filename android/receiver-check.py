#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-or-later
"""Read the current audio and video signal from one explicitly selected AVR.

While playing a test file, run python3 android/receiver-check.py RECEIVER_LAN_IP
using a numeric private LAN address. Run with --self-test for offline tests.
No discovery, configuration, power or input selection commands are sent.
TCP port 60128 must already be reachable. Null means the AVR did not report
that field. A listening mode or output channel count cannot establish the
received codec. Video output is the AVR's report, not a panel measurement.

Field reference: https://github.com/miracle2k/onkyo-eiscp/blob/master/eiscp-commands.yaml
"""

import argparse
import ipaddress
import json
import socket
import struct
import sys
import time
import unittest
from unittest.mock import patch


HEADER = struct.Struct(">4sIIB3s")
COMMANDS = (b"IFA", b"IFV")
MAX_PAYLOAD = 4096
TIMEOUT = 4.0


def lan_address(value):
    try:
        address = ipaddress.ip_address(value)
    except ValueError as exc:
        raise argparse.ArgumentTypeError("Supply a numeric receiver LAN address.") from exc
    packed = address.packed
    if address.version == 4:
        private = (packed[0] == 10 or packed[:2] == bytes((192, 168))
                   or (packed[0] == 172 and 16 <= packed[1] <= 31))
    else:
        private = packed[0] & 0xfe == 0xfc and not address.scope_id
    if not private:
        raise argparse.ArgumentTypeError("Use a private LAN IPv4 or unique-local IPv6 address.")
    return str(address)


def request(command):
    if command not in COMMANDS:
        raise ValueError("Unsupported query")
    payload = b"!1" + command + b"QSTN\r"
    return HEADER.pack(b"ISCP", HEADER.size, len(payload), 1, bytes(3)) + payload


def read_exact(conn, size, deadline):
    data = bytearray()
    while len(data) < size:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError("Receiver reply timed out")
        conn.settimeout(remaining)
        block = conn.recv(size - len(data))
        if not block:
            raise EOFError("Receiver closed the connection before completing the reply")
        data.extend(block)
    return bytes(data)


def reply(conn, deadline):
    magic, header_size, size, version, reserved = HEADER.unpack(
        read_exact(conn, HEADER.size, deadline))
    if (magic != b"ISCP" or header_size != HEADER.size or version != 1
            or reserved != bytes(3) or not 6 <= size <= MAX_PAYLOAD):
        raise ValueError("Invalid eISCP packet header")
    payload = read_exact(conn, size, deadline)
    if not payload.startswith(b"!1") or not payload[2:5].isalnum():
        raise ValueError("Invalid receiver command header")
    if payload[-1] not in b"\r\n\x1a":
        raise ValueError("Missing eISCP terminator")
    return payload[2:5], payload[5:].rstrip(b"\r\n\x1a")


def decode(command, data):
    text = data.decode("utf-8")
    if not text.isprintable():
        raise ValueError("Unexpected control character in receiver information")
    if text.strip() in ("", "N/A", "N/A,", "N/A, "):
        return None
    fields = [item.strip() or None for item in text.split(",")]
    required = 6 if command == b"IFA" else 8
    if len(fields) < required:
        raise ValueError("Incomplete " + command.decode("ascii") + " reply")

    def group(names, offset=0):
        result = {}
        for index, key in enumerate(names, offset):
            result[key] = fields[index] if index < len(fields) else None
        return result

    if command == b"IFA":
        return {
            "input": group(("port", "codec", "sample_rate", "channels")),
            "listening_mode": fields[4],
            "output": group(("channels", "sample_rate"), 5),
        }
    video = ("port", "resolution_and_rate", "color", "depth")
    return {
        "input": group(video),
        "output": group(video, 4),
        "picture_mode": fields[8] if len(fields) > 8 else None,
    }


def inspect(conn):
    conn.settimeout(TIMEOUT)
    for command in COMMANDS:
        conn.sendall(request(command))
    deadline = time.monotonic() + TIMEOUT
    pending = {b"IFA": "audio", b"IFV": "video"}
    result = {}
    while pending:
        try:
            command, data = reply(conn, deadline)
        except (OSError, EOFError, ValueError) as exc:
            result["error"] = str(exc)
            result["missing"] = list(pending.values())
            break
        # The receiver can interleave unsolicited notifications and echoes.
        if command not in pending or data == b"QSTN":
            continue
        key = pending.pop(command)
        try:
            result[key] = decode(command, data)
        except ValueError as exc:
            result[key] = {"error": str(exc)}
    return result


class OfflineTests(unittest.TestCase):
    class Connection:
        def __init__(self, raw):
            self.raw = raw
            self.sent = []

        def settimeout(self, timeout):
            if timeout <= 0:
                raise AssertionError("Nonpositive timeout")

        def recv(self, n):
            count = min(n, 3)
            data, self.raw = self.raw[:count], self.raw[count:]
            return data

        def sendall(self, data):
            self.sent.append(data)

    @staticmethod
    def packet(body):
        return HEADER.pack(b"ISCP", 16, len(body), 1, bytes(3)) + body

    def test_fragmented_reordered_replies(self):
        conn = self.Connection(
            self.packet(b"!1VOL42\x1a") + request(b"IFA") +
            self.packet(b"!1IFVHDMI,2160p24,YCbCr,10bit,MAIN,1080p24,RGB,8bit,Direct,\x1a\r\n") +
            self.packet(b"!1IFAHDMI,DTS,48 kHz,5.1,Surround,7.1,96 kHz,\r"))
        result = inspect(conn)
        self.assertEqual(conn.sent, [self.packet(b"!1IFAQSTN\r"), self.packet(b"!1IFVQSTN\r")])
        self.assertEqual(result["audio"]["input"]["codec"], "DTS")
        self.assertEqual(result["audio"]["input"]["channels"], "5.1")
        self.assertEqual(result["audio"]["listening_mode"], "Surround")
        self.assertEqual(result["audio"]["output"]["channels"], "7.1")
        self.assertEqual(result["video"]["input"]["resolution_and_rate"], "2160p24")
        self.assertEqual(result["video"]["output"]["resolution_and_rate"], "1080p24")

    def test_blank_input_and_partial_result(self):
        result = inspect(self.Connection(self.packet(b"!1IFAHDMI,,,,Stereo,2.0,\x1a")))
        self.assertIsNone(result["audio"]["input"]["codec"])
        self.assertIsNone(result["audio"]["input"]["channels"])
        self.assertEqual(result["missing"], ["video"])
        self.assertIsNone(decode(b"IFV", b"N/A"))

    def test_invalid_frames(self):
        valid = self.packet(b"!1IFAabc\r")
        for index, value in ((0, 65), (7, 15), (8, 1), (11, 3), (12, 2), (13, 1),
                             (16, 0), (17, 65), (18, 0), (-1, 65)):
            broken = bytearray(valid)
            broken[index] = value
            with self.subTest(index=index):
                with self.assertRaises(ValueError):
                    reply(self.Connection(bytes(broken)), time.monotonic()+1)
        with self.assertRaises(EOFError):
            reply(self.Connection(valid[:-1]), time.monotonic()+1)
        with self.assertRaises(TimeoutError):
            reply(self.Connection(valid), time.monotonic()-1)
        for data in (b"HDMI,PCM", b"HDMI,\x1b,,,,", b"\xff,,,,,"):
            with self.assertRaises(ValueError):
                decode(b"IFA", data)

    def test_query_and_address_limits(self):
        for command in (b"SLI", b"PWR", b"IFA\r!1"):
            with self.assertRaises(ValueError):
                request(command)
        for bad in ("localhost", "receiver.local", "::1", "::", "ff02::1"):
            with self.assertRaises(argparse.ArgumentTypeError):
                lan_address(bad)
        for address in (ipaddress.ip_address(10 << 24 | 1), ipaddress.ip_address(0xfd << 120 | 1)):
            self.assertEqual(lan_address(str(address)), str(address))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("receiver", nargs="?", type=lan_address, help="Numeric private receiver LAN IP")
    parser.add_argument("--self-test", action="store_true", help="Test using synthetic data only")
    args = parser.parse_args()
    if args.self_test:
        if args.receiver:
            parser.error("Omit the receiver address for offline tests.")
        with patch("socket.create_connection", side_effect=AssertionError("Offline tests only")):
            suite = unittest.defaultTestLoader.loadTestsFromTestCase(OfflineTests)
            return 0 if unittest.TextTestRunner().run(suite).wasSuccessful() else 1
    if not args.receiver:
        parser.error("Supply the receiver LAN IP or --self-test.")
    try:
        with socket.create_connection((args.receiver, 60128), timeout=TIMEOUT) as conn:
            result = inspect(conn)
    except OSError as exc:
        print("Receiver query failed. " + str(exc), file=sys.stderr)
        return 1
    print(json.dumps(result, indent=2))
    return int("error" in result or any(isinstance(v, dict) and "error" in v for v in result.values()))


if __name__ == "__main__":
    sys.exit(main())

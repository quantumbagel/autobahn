#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Writes the annotated hex fixtures in ../resources/fixtures/headunit/.

An encoder of its own (varints, tags, lengths), sharing nothing with :link's ProtoWriter, so the production decoder is
checked against bytes it did not make. Field numbers are the documented ones (link/PROVENANCE.md); every value is
synthetic. Each output line is the bytes of one field (tag, length, value) and a comment naming it; nested messages
follow their header line, indented. Run from this directory: python3 make_headunit_fixtures.py
"""
import os

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'resources', 'fixtures', 'headunit')


def varint(n):
    if n < 0:
        n &= (1 << 64) - 1  # protobuf: a negative int32 is ten bytes
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        if n:
            out.append(b | 0x80)
        else:
            out.append(b)
            return bytes(out)


def key(field, wire):
    return varint((field << 3) | wire)


# A node is (bytes_of_this_line, comment, children). Leaves have no children.
def v(field, value, what):
    return (key(field, 0) + varint(value), f'{field} varint {value}: {what}', [])


def s(field, text, what):
    raw = text.encode('utf-8')
    return (key(field, 2) + varint(len(raw)) + raw, f'{field} string "{text}": {what}', [])


def b(field, raw, what):
    return (key(field, 2) + varint(len(raw)) + raw, f'{field} bytes ({len(raw)}): {what}', [])


def packed(field, values, what):
    body = b''.join(varint(x) for x in values)
    return (key(field, 2) + varint(len(body)) + body, f'{field} packed varints {values}: {what}', [])


def m(field, what, *children):
    body = b''.join(flatten(c) for c in children)
    return (key(field, 2) + varint(len(body)), f'{field} message ({len(body)} bytes): {what}', list(children))


def flatten(node):
    head, _, children = node
    return head + b''.join(flatten(c) for c in children)


def lines(node, depth):
    head, comment, children = node
    out = [f'{"  " * depth}{head.hex(" ")}  # {comment}']
    for c in children:
        out += lines(c, depth + 1)
    return out


def write(name, title, message_id, fields, raw_body=None):
    text = [
        '# SPDX-License-Identifier: GPL-3.0-or-later',
        f'# {title}',
        '# Synthetic: hand-built by link/src/test/fixtures/make_headunit_fixtures.py from documented field numbers.',
        '# Not a capture, and no value in it came from one. Hex pairs; "#" to the end of a line is a comment.',
        f'{message_id >> 8:02x} {message_id & 0xFF:02x}  # message id 0x{message_id:04x}',
    ]
    if raw_body is not None:
        text += raw_body
        body = b''
    else:
        for f in fields:
            text += lines(f, 0)
    with open(os.path.join(OUT, name), 'w') as fh:
        fh.write('\n'.join(text) + '\n')
    with open(os.path.join(OUT, name + '.license'), 'w') as fh:
        fh.write('SPDX-License-Identifier: GPL-3.0-or-later\n'
                 'Synthetic fixture written for Autobahn tests: hand-encoded protocol bytes, not a capture of any car.\n')


def video_format(resolution, wmargin, hmargin, density, extra):
    return m(4, 'video configuration',
             v(1, resolution, 'resolution (3 = 1920x1080, 2 = 1280x720, 1 = 800x480)'),
             v(2, 1, 'frame rate (1 = 60 fps)'),
             v(3, wmargin, 'width margin'),
             v(4, hmargin, 'height margin'),
             v(5, density, 'density (dpi)'),
             v(6, extra[0], 'decoder additional depth (not read by Autobahn)'),
             v(7, extra[1], 'viewing distance (not read)'),
             v(8, extra[2], 'pixel aspect ratio x 10^4 (not read)'),
             v(9, density, 'real density'),
             v(10, 3, 'video codec type: H.264 Baseline, on the format only'))


def service_list():
    services = [
        m(1, 'service: sensors',
          v(1, 2, 'service id'),
          m(2, 'sensor source', *[m(1, 'sensor', v(1, t, 'sensor type')) for t in (1, 3, 5, 7, 8, 10, 13, 15, 17)])),
        m(1, 'service: media audio sink',
          v(1, 6, 'service id'),
          m(3, 'media sink',
            v(1, 1, 'available type: PCM'),
            v(2, 3, 'audio stream type: media'),
            m(3, 'audio configuration', v(1, 48000, 'sample rate'), v(2, 16, 'bits'), v(3, 2, 'channels')))),
        m(1, 'service: guidance audio sink (not used by Autobahn)',
          v(1, 8, 'service id'),
          m(3, 'media sink',
            v(1, 1, 'available type: PCM'),
            v(2, 1, 'audio stream type: guidance'),
            m(3, 'audio configuration', v(1, 16000, 'sample rate'), v(2, 16, 'bits'), v(3, 1, 'channels')))),
        m(1, 'service: microphone',
          v(1, 11, 'service id'),
          m(5, 'media source',
            v(1, 1, 'available type: PCM'),
            m(2, 'audio configuration', v(1, 16000, 'sample rate'), v(2, 16, 'bits'), v(3, 1, 'channels')))),
        m(1, 'service: Bluetooth-like (field 6, not used by Autobahn)',
          v(1, 41, 'service id'),
          m(6, 'opaque to Autobahn', s(1, '02:00:00:00:00:01', 'a locally administered all-zero address'),
            v(2, 1, 'a number'), v(2, 4, 'another'))),
        m(1, 'service: vendor extension (field 12, not used)',
          v(1, 42, 'service id'),
          m(12, 'opaque to Autobahn', s(1, 'dev.example.fixture.extension', 'a made-up name'),
            b(2, bytes(range(8)), 'an opaque payload'))),
        m(1, 'service: main display',
          v(1, 26, 'service id'),
          m(3, 'media sink: no available type (field 1) at all',
            video_format(3, 176, 360, 240, (0, 0, 10000)),
            video_format(2, 0, 200, 160, (0, 0, 10000)),
            video_format(1, 0, 150, 120, (0, 0, 10000)),
            v(6, 0, 'display id'),
            v(7, 0, 'display type: main'))),
        m(1, 'service: input',
          v(1, 27, 'service id'),
          m(4, 'input source',
            packed(1, [4, 84, 87, 88, 126, 127, 65537, 65538, 65540],
                   'key codes: BACK, SEARCH, next, previous, play, pause, MEDIA, NAVIGATION, TEL (no HOME)'),
            m(2, 'touchscreen', v(1, 1744, 'width'), v(2, 720, 'height'), v(3, 1, 'type: capacitive')),
            v(5, 0, 'display id'))),
    ]
    identity = [
        s(2, 'Testmark', 'make'),
        s(3, 'Fixture Sedan', 'model'),
        s(4, '2025', 'year'),
        s(7, 'Simhead', 'head unit make'),
        s(8, 'SH-F1', 'head unit model'),
        s(9, 'fixture-build-1', 'software build'),
        s(10, '1.0-fixture', 'software version'),
        s(14, 'Fixture Car', 'display name'),
        m(16, 'ping configuration-like (not read by Autobahn)',
          v(1, 2500, 'a period'), v(2, 900, 'another'), v(3, 150, 'another'), v(4, 4, 'a count')),
        m(17, 'head-unit info',
          s(1, 'Testmark', 'make'),
          s(2, 'Fixture Sedan', 'model'),
          s(3, '2025', 'year'),
          s(4, '00000000000000000', 'vehicle id (all zeros; Autobahn never reads it)'),
          s(5, 'Simhead', 'head unit make'),
          s(6, 'SH-F1', 'head unit model'),
          s(7, 'fixture-build-1', 'software build'),
          s(8, '1.0-fixture', 'software version')),
    ]
    return services + identity


def main():
    os.makedirs(OUT, exist_ok=True)
    write('real-shaped-service-discovery.hex',
          'Service discovery response shaped like the earlier project car\'s: codec on each video format, packed key '
          'codes, unused services and fields, the head-unit info block.',
          0x0006, service_list())
    write('version-request-4-1.hex', 'Version request for protocol 4.1 (not protobuf: two big-endian u16).', 0x0001,
          None, raw_body=['00 04  # major 4', '00 01  # minor 1'])
    write('sensor-batch.hex', 'Sensor batch: speed, gear, parking brake, night mode, driving status.', 0x8003, [
        m(3, 'speed', v(1, 2500, 'speed in m/s x 1000 (2.5 m/s)')),
        m(7, 'parking brake', v(1, 0, 'released')),
        m(8, 'gear', v(1, 100, 'drive')),
        m(10, 'night mode', v(1, 1, 'night')),
        m(13, 'driving status', v(1, 1, 'restricted (moving)')),
    ])
    write('touch-event.hex', 'Input report: one finger down.', 0x8001, [
        v(1, 123456789, 'timestamp (head unit units)'),
        m(3, 'touch event',
          m(1, 'pointer', v(1, 872, 'x'), v(2, 360, 'y'), v(3, 0, 'pointer id')),
          v(2, 0, 'action index'),
          v(3, 0, 'action: down')),
    ])
    write('key-press-only.hex', 'Input report: the Talk key (SEARCH) pressed, with no release ever sent.', 0x8001, [
        v(1, 123460000, 'timestamp'),
        m(4, 'key event',
          m(1, 'key', v(1, 84, 'key code: SEARCH'), v(2, 1, 'down'), v(3, 0, 'meta state'), v(4, 0, 'not long'))),
    ])
    write('audio-focus-notification.hex', 'Audio focus notification: loss, unasked.', 0x0013, [
        v(1, 3, 'focus state: loss'),
        v(2, 1, 'unsolicited'),
    ])
    write('video-focus-notification.hex', 'Video focus notification: projected, unasked.', 0x8008, [
        v(1, 1, 'focus: projected'),
        v(2, 1, 'unsolicited'),
    ])


if __name__ == '__main__':
    main()

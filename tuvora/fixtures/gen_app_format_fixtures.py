#!/usr/bin/env python3
"""Generates the two tiny format fixtures the Tuvora apps use to prove which media3 engine they ship.

  zlib_subtitle.mkv  Matroska, one S_TEXT/UTF8 track whose samples are zlib-compressed
                     (ContentCompAlgo 0). Stock media3 1.11.0 throws "ContentCompAlgo 0 not
                     supported"; the engine with halibiram dd06860ad1 decodes the cue text.
  bdav_192.m2ts      Blu-ray BDAV M2TS: 192-byte packets (4-byte arrival timestamp + 188-byte TS
                     packet), PMT with HDMV TrueHD (0x83) and HDMV PGS (0x90). Stock 1.11.0 does not
                     sniff a 192-byte stride; the engine with halibiram 1e456af938 + 7fa921a80a
                     extracts both streams.

The M2TS layout is a Python port of upstream's BdavM2tsExtractorTest.buildSyntheticBdavM2ts()
(halibiram/media 7fa921a80a), minus the DTS-HD stream. Output is deterministic.

Usage: gen_app_format_fixtures.py <output dir>
"""
import os
import struct
import sys
import zlib

SUBTITLE_TEXT = b"Tuvora zlib cue"

# ---------------------------------------------------------------- Matroska


def _vint_size(n):
    # 8-byte EBML size (0x01 marker + 7 bytes): always valid, keeps the writer simple.
    return bytes([0x01]) + n.to_bytes(7, "big")


def _el(element_id, payload):
    id_bytes = element_id.to_bytes((element_id.bit_length() + 7) // 8, "big")
    return id_bytes + _vint_size(len(payload)) + payload


def _uint(element_id, value):
    length = max(1, (value.bit_length() + 7) // 8)
    return _el(element_id, value.to_bytes(length, "big"))


def _str(element_id, value):
    return _el(element_id, value.encode("ascii"))


def build_zlib_subtitle_mkv():
    ebml_header = _el(
        0x1A45DFA3,
        _uint(0x4286, 1)
        + _uint(0x42F7, 1)
        + _uint(0x42F2, 4)
        + _uint(0x42F3, 8)
        + _str(0x4282, "matroska")
        + _uint(0x4287, 4)
        + _uint(0x4285, 2),
    )
    info = _el(0x1549A966, _uint(0x2AD7B1, 1_000_000) + _el(0x4489, struct.pack(">d", 2000.0)))
    content_encoding = _el(
        0x6240,
        _uint(0x5031, 0)  # ContentEncodingOrder
        + _uint(0x5032, 1)  # ContentEncodingScope: all frame contents
        + _uint(0x5033, 0)  # ContentEncodingType: compression
        + _el(0x5034, _uint(0x4254, 0)),  # ContentCompression { ContentCompAlgo = 0 (zlib) }
    )
    track = _el(
        0xAE,
        _uint(0xD7, 1)  # TrackNumber
        + _uint(0x73C5, 1)  # TrackUID
        + _uint(0x83, 0x11)  # TrackType: subtitle
        + _str(0x86, "S_TEXT/UTF8")
        + _str(0x22B59C, "eng")
        + _el(0x6D80, content_encoding),
    )
    tracks = _el(0x1654AE6B, track)
    compressed = zlib.compress(SUBTITLE_TEXT, 9)
    block = bytes([0x81]) + struct.pack(">h", 0) + bytes([0x00]) + compressed
    block_group = _el(0xA0, _el(0xA1, block) + _uint(0x9B, 1000))  # Block + BlockDuration
    cluster = _el(0x1F43B675, _uint(0xE7, 0) + block_group)
    segment = _el(0x18538067, info + tracks + cluster)
    return ebml_header + segment


# ---------------------------------------------------------------- BDAV M2TS

TS_PACKET_SIZE = 188
PMT_PID = 0x0100
PCR_PID = 0x1001
TRUEHD_PID = 0x1100
PGS_PID = 0x1200
STREAM_TYPE_HDMV_TRUEHD = 0x83
STREAM_TYPE_HDMV_PGS = 0x90
PGS_SEGMENT_PCS = 0x16
PGS_SEGMENT_END = 0x80


def _crc32_mpeg2(data):
    crc = 0xFFFFFFFF
    for byte in data:
        crc ^= byte << 24
        for _ in range(8):
            crc = ((crc << 1) ^ 0x04C11DB7) if crc & 0x80000000 else (crc << 1)
            crc &= 0xFFFFFFFF
    return crc


def _with_pointer_and_crc(section):
    return bytes([0x00]) + section + _crc32_mpeg2(section).to_bytes(4, "big")


def _section_packet(pid, cc, section):
    packet = bytearray([0xFF] * TS_PACKET_SIZE)
    packet[0:4] = bytes([0x47, 0x40 | ((pid >> 8) & 0x1F), pid & 0xFF, 0x10 | (cc & 0x0F)])
    packet[4 : 4 + len(section)] = section
    return bytes(packet)


def _pat(cc):
    section = bytes(
        [0x00, 0xB0, 0x0D, 0x00, 0x01, 0xC1, 0x00, 0x00, 0x00, 0x01,
         0xE0 | ((PMT_PID >> 8) & 0x1F), PMT_PID & 0xFF]
    )
    return _section_packet(0, cc, _with_pointer_and_crc(section))


def _pmt(cc):
    body = bytearray([0x00, 0x01, 0xC1, 0x00, 0x00, 0xE0 | ((PCR_PID >> 8) & 0x1F), PCR_PID & 0xFF])
    body += bytes([0xF0, 0x06, 0x05, 0x04]) + b"HDMV"  # HDMV registration descriptor
    for stream_type, pid in ((STREAM_TYPE_HDMV_TRUEHD, TRUEHD_PID), (STREAM_TYPE_HDMV_PGS, PGS_PID)):
        body += bytes([stream_type, 0xE0 | ((pid >> 8) & 0x1F), pid & 0xFF, 0xF0, 0x00])
    section_length = len(body) + 4
    section = bytes([0x02, 0xB0 | ((section_length >> 8) & 0x0F), section_length & 0xFF]) + bytes(body)
    return _section_packet(PMT_PID, cc, _with_pointer_and_crc(section))


def _pcr(pid, cc, pcr_base):
    packet = bytearray([0xFF] * TS_PACKET_SIZE)
    packet[0:6] = bytes([0x47, (pid >> 8) & 0x1F, pid & 0xFF, 0x20 | (cc & 0x0F), 183, 0x10])
    packet[6:12] = bytes(
        [(pcr_base >> 25) & 0xFF, (pcr_base >> 17) & 0xFF, (pcr_base >> 9) & 0xFF,
         (pcr_base >> 1) & 0xFF, ((pcr_base & 1) << 7) | 0x7E, 0x00]
    )
    return bytes(packet)


def _pes(pid, cc, pts, payload):
    pes = bytearray([0x00, 0x00, 0x01, 0xBD])
    pes += (3 + 5 + len(payload)).to_bytes(2, "big")
    pes += bytes([0x80, 0x80, 0x05])
    pes += bytes(
        [0x21 | (((pts >> 30) & 0x07) << 1), (pts >> 22) & 0xFF, 0x01 | (((pts >> 15) & 0x7F) << 1),
         (pts >> 7) & 0xFF, 0x01 | ((pts & 0x7F) << 1)]
    )
    pes += payload
    packet = bytearray(TS_PACKET_SIZE)
    packet[0:3] = bytes([0x47, 0x40 | ((pid >> 8) & 0x1F), pid & 0xFF])
    stuffing = TS_PACKET_SIZE - 4 - len(pes)
    if stuffing > 0:
        packet[3] = 0x30 | (cc & 0x0F)
        packet[4] = stuffing - 1
        if stuffing > 1:
            packet[5] = 0x00
            for i in range(6, 4 + stuffing):
                packet[i] = 0xFF
        packet[4 + stuffing :] = pes
    else:
        packet[3] = 0x10 | (cc & 0x0F)
        packet[4:] = pes
    return bytes(packet)


def _null():
    packet = bytearray(TS_PACKET_SIZE)
    packet[0:4] = bytes([0x47, 0x1F, 0xFF, 0x10])
    return bytes(packet)


def _truehd_major_sync_unit():
    unit = bytearray(16)
    words = len(unit) // 2
    unit[0] = (words >> 8) & 0x0F
    unit[1] = words & 0xFF
    unit[4:8] = bytes([0xF8, 0x72, 0x6F, 0xBA])
    info = (0x0F << 15) | 0x1F  # 48 kHz, 8-channel arrangement
    unit[8:12] = info.to_bytes(4, "big")
    return bytes(unit)


def build_bdav_m2ts():
    cc = {}

    def next_cc(pid):
        value = cc.get(pid, 0)
        cc[pid] = value + 1
        return value

    out = bytearray()

    def bdav(header_byte0, packet):
        assert len(packet) == TS_PACKET_SIZE
        # 0x47 is planted in some arrival timestamps on purpose: the reader must not sync on it.
        out.extend(bytes([header_byte0, 0x12, 0x34, 0x56]) + packet)

    bdav(0x47, _pat(next_cc(0)))
    bdav(0x47, _pmt(next_cc(PMT_PID)))
    bdav(0x01, _pcr(PCR_PID, next_cc(PCR_PID), 0))
    bdav(0x47, _pes(TRUEHD_PID, next_cc(TRUEHD_PID), 9_000, bytes([0x0B, 0x77, 0, 1, 2, 3])))
    bdav(0x02, _pes(TRUEHD_PID, next_cc(TRUEHD_PID), 90_000, _truehd_major_sync_unit()))
    pgs = bytes([PGS_SEGMENT_PCS, 0x00, 0x02, 0x01, 0x02, PGS_SEGMENT_END, 0x00, 0x00])
    bdav(0x47, _pes(PGS_PID, next_cc(PGS_PID), 180_000, pgs))
    bdav(0x03, _pcr(PCR_PID, next_cc(PCR_PID), 225_000))
    for _ in range(4):
        bdav(0x47, _null())
    bdav(0x04, _pcr(PCR_PID, next_cc(PCR_PID), 450_000))
    for _ in range(4):
        bdav(0x05, _null())
    return bytes(out)


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    out_dir = sys.argv[1]
    os.makedirs(out_dir, exist_ok=True)
    for name, data in (("zlib_subtitle.mkv", build_zlib_subtitle_mkv()), ("bdav_192.m2ts", build_bdav_m2ts())):
        with open(os.path.join(out_dir, name), "wb") as f:
            f.write(data)
        print(f"{name}: {len(data)} bytes")


if __name__ == "__main__":
    main()

"""The PNG reader behind the form screenshot tests must see the real pixels of every row filter."""

import base64
import struct
import sys
import unittest
import zlib
from pathlib import Path
from unittest import mock


def chunk(kind, body):
    return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))


def png(width, rows, end=True):
    raw = b"".join(rows)
    data = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, len(rows), 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw)))
    return base64.b64encode(data + (chunk(b"IEND", b"") if end else b"")).decode()


class PngColoursTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        with mock.patch.object(sys, "path", [str(Path(__file__).resolve().parents[1])] + sys.path):
            import harness
            cls.harness = harness

    def test_every_filter_gives_the_same_pixels(self):
        first, second = bytes([10, 20, 30, 200, 210, 220]), bytes([15, 25, 35, 100, 110, 120])
        expected = {first[:3]: 1, first[3:]: 1, second[:3]: 1, second[3:]: 1}
        filtered = {
            0: second,
            1: bytes([15, 25, 35, 85, 85, 85]),
            2: bytes([5, 5, 5, 156, 156, 156]),
            3: bytes([10, 15, 20, 249, 249, 249]),
            4: bytes([5, 5, 5, 156, 156, 156]),
        }
        for kind, row in filtered.items():
            with self.subTest(filter=kind):
                blob = png(2, [b"\0" + first, bytes([kind]) + row])
                self.assertEqual(expected, dict(self.harness.png_colours(blob)))

    def test_a_flat_image_has_one_colour(self):
        self.assertEqual({b"\xff\xff\xff": 6}, dict(self.harness.png_colours(png(3, [b"\0" + b"\xff" * 9] * 2))))

    def test_a_cut_image_is_refused(self):
        with self.assertRaises(AssertionError):
            self.harness.png_colours(png(1, [b"\0abc"], end=False))


if __name__ == "__main__":
    unittest.main()

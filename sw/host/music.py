#!/usr/bin/env python3
"""Gives songs to the music player in the board's shell (its `music` command), over the USB serial port.

    python sw/host/music.py COM3 sw/music                       # Windows: every song in a folder
    python sw/host/music.py /dev/ttyUSB0 a.mp3 b.flac           # Linux: these songs

The player on the board chooses, pauses and seeks; this script only answers what it asks for, and remembers
nothing in between. So it does not matter which of the two starts first. The protocol: sw/player/stream.h.

ffmpeg turns any audio file into what the board plays: mono, 8000 samples per second, unsigned 8-bit. Each song
is made as loud as it can be without distortion; the volume is set on the board.

The titles are the names of the files. The board's screen has no Chinese characters: what it cannot show is left
out, and if nothing remains the song is called "Song 1" or so.

Needs ffmpeg on the PATH, and pyserial (pip install pyserial).
"""

import argparse
import array
import sys
from collections import deque
from pathlib import Path

from play import BAUD, SAMPLE_RATE, SILENCE, clock, run_ffmpeg

SONG_FILES = {".mp3", ".aac", ".m4a", ".flac", ".wav", ".ogg", ".opus", ".wma"}
BLOCK = 256
LIST = 0xFF  # the "song" that is the list of songs
LIST_BLOCKS = 2
ENTRY = 32
MAX_SONGS = 12  # lines on the board's screen
MAX_BLOCKS = 0xFFFF  # 35 minutes
REQUEST = 5  # bytes


def find_songs(names):
    """The files, with every folder replaced by the songs in it."""
    files = []
    for name in names:
        path = Path(name)
        if path.is_dir():
            files += sorted(f for f in path.iterdir() if f.suffix.lower() in SONG_FILES)
        elif path.is_file():
            files.append(path)
        else:
            sys.exit(f"找不到 {path}")
    return files


def title_of(path, number):
    """What the board's screen can show of the file's name: code page 437, at most 30 characters."""
    text = "".join(c for c in path.stem if c.isprintable()).encode("cp437", "ignore").decode("cp437")
    return " ".join(text.split()).strip("-_ ")[: ENTRY - 2] or f"Song {number}"


def convert(path):
    """The song as bytes, a whole number of blocks: unsigned 8-bit samples, as loud as possible."""
    samples = array.array("h")
    samples.frombytes(run_ffmpeg(path, ["-f", "s16le"]))
    if sys.byteorder == "big":
        samples.byteswap()
    peak = max(max(samples, default=0), -min(samples, default=0), 1)
    data = bytes([SILENCE + round(s * 127 / peak) for s in samples])
    return data + bytes([SILENCE]) * (-len(data) % BLOCK)


def check(data):
    """The two bytes after a block that let the board see whether it arrived undamaged."""
    a = b = 0
    for byte in data:
        a += byte
        b += a
    return bytes([a & 0xFF, b & 0xFF])


class Server:
    """Answers the board's requests. `songs` is a list of (title, samples)."""

    def __init__(self, songs):
        entries = [
            (len(samples) // BLOCK).to_bytes(2, "little") + title.encode("cp437").ljust(ENTRY - 2, b"\0")
            for title, samples in songs
        ]
        self.data = {i: samples for i, (_, samples) in enumerate(songs)}
        self.data[LIST] = b"".join(entries).ljust(LIST_BLOCKS * BLOCK, b"\0")
        self.received = bytearray()
        self.queue = deque()  # (song, block) still to send

    def take(self, data):
        """Takes bytes from the board, and queues what they ask for."""
        self.received += data
        while len(self.received) >= REQUEST:
            r = self.received[:REQUEST]
            if r[0] != ord("R") or (sum(r[:4]) + r[4]) & 0xFF != 0xFF:
                del self.received[0]  # not the start of a request: look further on
                continue
            del self.received[:REQUEST]
            song, block = r[1], r[2] | r[3] << 8
            # A request that does not go on from the last one: the board no longer needs what it asked for before.
            if self.queue and self.queue[-1] != (song, block - 1):
                self.queue.clear()
            self.queue.append((song, block))

    def answer(self):
        """The next answer, or None if there is nothing to send."""
        while self.queue:
            song, block = self.queue.popleft()
            data = self.data.get(song, b"")[block * BLOCK : (block + 1) * BLOCK]
            if data:
                return b"S" + bytes([song, block & 0xFF, block >> 8]) + data + check(data)
        return None


def serve(port, server, log=print):
    """Answers forever. `port` is an open serial port with a short timeout."""
    playing = None
    while True:
        server.take(port.read(max(1, port.in_waiting)))
        # Not too much at a time: what is already on its way cannot be taken back when the board changes its mind.
        while port.out_waiting <= BLOCK and server.queue:
            song = server.queue[0][0]
            answer = server.answer()
            if answer is None:
                break
            port.write(answer)
            if song != playing:
                playing = song
                log("板子取走了歌单" if song == LIST else f"正在传第 {song + 1} 首")


def main():
    parser = argparse.ArgumentParser(description="给板子上 shell 的 music 命令（音乐播放器）提供歌曲")
    parser.add_argument("port", help="板子的串口，例如 COM3 或 /dev/ttyUSB0")
    parser.add_argument("songs", nargs="+", help="音频文件，或者放歌的文件夹；ffmpeg 能读的格式都行")
    args = parser.parse_args()

    try:
        import serial
    except ImportError:
        sys.exit("缺少 pyserial：pip install pyserial")

    files = find_songs(args.songs)
    if not files:
        sys.exit("没有找到歌")
    if len(files) > MAX_SONGS:
        print(f"找到 {len(files)} 首，板子上最多列 {MAX_SONGS} 首，只用前 {MAX_SONGS} 首")
        files = files[:MAX_SONGS]
    songs = []
    for i, path in enumerate(files, 1):
        title, samples = title_of(path, i), convert(path)
        if not samples:
            sys.exit(f"{path} 里没有声音")
        if len(samples) > MAX_BLOCKS * BLOCK:
            print(f"{path} 太长，只放前 {clock(MAX_BLOCKS * BLOCK / SAMPLE_RATE)}")
            samples = samples[: MAX_BLOCKS * BLOCK]
        songs.append((title, samples))
        print(f"{i:2}. {title}（{path.name}，{clock(len(samples) / SAMPLE_RATE)}）")

    try:
        with serial.Serial(args.port, BAUD, timeout=0.005) as port:
            port.reset_input_buffer()  # requests from before the port was opened are stale
            print("准备好了。在板子的命令行里敲 music。按 Ctrl-C 停止")
            serve(port, Server(songs))
    except KeyboardInterrupt:
        print("\n已停止")
    except serial.SerialException as e:
        sys.exit(f"串口出错：{e}")


if __name__ == "__main__":
    main()

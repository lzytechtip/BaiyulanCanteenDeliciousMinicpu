#!/usr/bin/env python3
"""Plays a song on the EGo1 board running sw/programs/play.S, over the USB serial port.

    python sw/host/play.py COM3 sw/music/song.mp3            # Windows
    python sw/host/play.py /dev/ttyUSB0 sw/music/song.mp3    # Linux
    python sw/host/play.py --preview sw/music/preview.wav sw/music/song.mp3   # no board: hear what it will sound like

ffmpeg turns any audio file into what the board plays: mono, 8000 samples per second, unsigned
8-bit (0x80 = silence). The board asks for samples (each byte it sends is a request for that many
samples, 64) and this script sends exactly as many as asked; see play.S for why.

Needs ffmpeg on the PATH, and pyserial (pip install pyserial) unless --preview is given.
"""

import argparse
import shutil
import subprocess
import sys
import time
import wave

SAMPLE_RATE = 8000  # fixed by the hardware (AudioPwm.sampleRate)
BAUD = 115200  # fixed by the hardware (UartPort.baudrate)
SILENCE = 0x80


def run_ffmpeg(path, output, start=0):
    """Decodes the song at `path`: mono, SAMPLE_RATE per second, in the format that the options in `output` say."""
    if shutil.which("ffmpeg") is None:
        sys.exit(
            "找不到 ffmpeg。Windows: winget install ffmpeg（装完重新打开终端）；"
            "Ubuntu/WSL: sudo apt install ffmpeg"
        )
    cmd = ["ffmpeg", "-v", "error", "-nostdin"]
    if start > 0:
        cmd += ["-ss", str(start)]
    cmd += ["-i", str(path), "-ac", "1", "-ar", str(SAMPLE_RATE), *output, "pipe:1"]
    result = subprocess.run(cmd, stdout=subprocess.PIPE)
    if result.returncode != 0:
        sys.exit(f"ffmpeg 转换 {path} 失败（错误信息见上）")
    return result.stdout


def convert(path, volume, start):
    """The song at `path` as bytes: mono, SAMPLE_RATE per second, unsigned 8-bit."""
    samples = run_ffmpeg(path, ["-af", f"volume={volume}", "-f", "u8"], start)
    # A quarter of a second of silence at the end: the board keeps playing its last sample.
    return samples + bytes([SILENCE]) * (SAMPLE_RATE // 4)


def preview(samples, path):
    """Writes the samples as a WAV file: 8-bit WAV is unsigned, exactly what the board plays."""
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(1)
        w.setframerate(SAMPLE_RATE)
        w.writeframes(samples)
    print(f"已写入 {path}：{len(samples) / SAMPLE_RATE:.1f} 秒，8000 Hz，8 位，单声道")


def clock(seconds):
    return f"{int(seconds) // 60}:{int(seconds) % 60:02d}"


def stream(port, samples, log=print):
    """Answers the board's requests with the samples, in order, until all are sent.

    `port` is an open serial port (or anything with in_waiting, read and write). Returns the number
    of samples sent.
    """
    sent = 0
    owed = 0  # samples asked for and not sent yet
    last_request = time.monotonic()
    warned = False
    shown = -1
    total = clock(len(samples) / SAMPLE_RATE)
    while sent < len(samples):
        requests = port.read(max(1, port.in_waiting))  # waits up to the port's timeout for one
        now = time.monotonic()
        if requests:
            owed += sum(requests)
            last_request = now
            warned = False
        elif not warned and now - last_request > 2:
            log("2 秒没有收到板子的请求：检查板子上下载的是不是 programs/play，串口是不是选对了")
            warned = True
        if owed > 0:
            chunk = samples[sent : sent + owed]
            port.write(chunk)
            sent += len(chunk)
            owed -= len(chunk)
        second = sent // SAMPLE_RATE
        if second != shown:
            shown = second
            log(f"\r{clock(second)} / {total}", end="", flush=True)
    log("")
    return sent


def main():
    parser = argparse.ArgumentParser(description="在 EGo1 板子（运行 programs/play）上通过串口放歌")
    parser.add_argument("port", nargs="?", help="板子的串口，例如 COM3 或 /dev/ttyUSB0")
    parser.add_argument("song", help="音频文件，ffmpeg 能读的格式都行（mp3、aac、wav ...）")
    parser.add_argument("--volume", type=float, default=0.5, help="音量倍数，默认 0.5；声音失真就调小")
    parser.add_argument("--start", type=float, default=0, help="从第几秒开始放")
    parser.add_argument("--preview", metavar="WAV", help="不连板子，只把转换结果存成 WAV 文件，在电脑上试听")
    args = parser.parse_args()

    samples = convert(args.song, args.volume, args.start)
    if args.preview:
        preview(samples, args.preview)
        return
    if args.port is None:
        parser.error("要给出串口（例如 COM3），或者用 --preview")

    try:
        import serial
    except ImportError:
        sys.exit("缺少 pyserial：pip install pyserial")

    print(f"{args.song}：{len(samples) / SAMPLE_RATE:.1f} 秒。按 Ctrl-C 停止")
    with serial.Serial(args.port, BAUD, timeout=0.05) as port:
        port.reset_input_buffer()  # requests from before the port was opened are stale
        try:
            stream(port, samples)
        except KeyboardInterrupt:
            print("\n已停止")
            return
        port.flush()
    print("放完了")


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Loads a program into the EGo1 board over the USB serial port, without Vivado.

    python sw/host/load.py COM3 c/hello              # Windows
    python sw/host/load.py /dev/ttyUSB0 c/hello      # Linux
    python sw/host/load.py COM3 c/shell              # back to the shell
    python sw/host/load.py COM3 c/hello --terminal   # then stay connected, as a serial terminal

The board must have been configured with a design in the unified layout; what it is running does not
matter. The program is one of sw/unified/ or sw/c/, named as for BoardTopVerilog, or the path of a .bin
file. Where make is installed it is built first; elsewhere sw/build/ must already hold it.

A break on the serial line restarts the board into its bootloader, sw/boot/boot.S, which describes the
protocol. The program is gone after power-off: the board then starts the one in its bitstream again.

Needs pyserial (pip install pyserial).
"""

import argparse
import shutil
import subprocess
import sys
import time
import zlib
from pathlib import Path

SW = Path(__file__).resolve().parent.parent
BAUD = 115200  # fixed by the hardware (UartPort.baudrate)
RAM_BYTES = 64 * 1024  # fixed by the hardware (UnifiedMemoryMap.defaultRamBytes)
BREAK_SECONDS = 0.05  # a break is anything longer than 14 bits, 0.12 ms
ANSWERS = {
    b"L": "板子说程序的长度不对",
    b"C": "校验和不对，传输中有字节丢了或错了。再试一次",
}


class LoadError(Exception):
    pass


def find_image(name):
    """The .bin file of a program; builds it first if it can."""
    if name.endswith(".bin"):
        path = Path(name)
        if not path.is_file():
            raise LoadError(f"找不到 {path}")
        return path
    sources = [SW / f"{name}{ext}" for ext in (".c", ".S")]
    source = next((s for s in sources if s.is_file()), None)
    if source is None or name.split("/")[0] not in ("c", "unified"):
        raise LoadError(f"没有程序 {name}：要写成 c/<名字> 或 unified/<名字>，例如 c/shell")
    path = SW / "build" / f"{name}.bin"
    if shutil.which("make"):
        if subprocess.run(["make", "-s", "-C", str(SW), f"build/{name}.hex"]).returncode != 0:
            raise LoadError(f"编译 {name} 失败（错误信息见上）")
    elif not path.is_file():
        raise LoadError(f"找不到 {path}：这台电脑上没有 make，先在 WSL 里运行 make -C sw build/{name}.hex")
    elif path.stat().st_mtime < max(f.stat().st_mtime for f in [source, *SW.glob("crt/*"), *SW.glob("games/*"), *SW.glob("player/*")]):
        print(f"注意：{source.name} 或它用到的文件比编译好的程序新，送到板子上的是旧的。先在 WSL 里运行 make -C sw build/{name}.hex")
    return path


def frame(image):
    """What the bootloader expects: start byte, length, image, CRC of length and image."""
    if not image:
        raise LoadError("程序是空的")
    if len(image) > RAM_BYTES:
        raise LoadError(f"程序有 {len(image)} 字节，板子的 RAM 只有 {RAM_BYTES} 字节")
    image += bytes(-len(image) % 4)
    body = len(image).to_bytes(4, "little") + image
    return b"\x55" + body + zlib.crc32(body).to_bytes(4, "little")


def wait_for_boot(port, seconds):
    """Reads until "BOOT" arrives, skipping what the interrupted program had sent. False if it does not come."""
    got = b""
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        got += port.read(1)
        if got.endswith(b"BOOT"):
            return True
    return False


def load(port, image):
    """Restarts the board and loads the image. `port` is an open serial port with a short timeout."""
    data = frame(image)
    port.send_break(BREAK_SECONDS)
    if not wait_for_boot(port, 2):
        raise LoadError("板子没有回应。检查串口号；板子上的设计要是统一布局、带 bootloader 的版本；串口终端要先关掉")
    port.write(data)
    port.flush()
    deadline = time.monotonic() + 3
    while time.monotonic() < deadline:
        answer = port.read(1)
        if answer == b"K":
            return
        if answer:
            raise LoadError(ANSWERS.get(answer, f"板子的回答看不懂：{answer!r}"))
    raise LoadError("程序送过去了，板子没有确认，可能有字节丢了。再试一次")


def terminal(port):
    """Shows what the board sends and sends what is typed, until Ctrl+]."""
    from serial.tools.miniterm import Miniterm

    term = Miniterm(port, eol="cr")
    term.exit_character = "\x1d"  # Ctrl+]
    term.set_rx_encoding("utf-8")
    term.set_tx_encoding("utf-8")
    print("--- 串口终端，按 Ctrl+] 退出 ---")
    term.start()
    try:
        term.join(True)
    except KeyboardInterrupt:
        pass
    term.stop()
    term.join()


def main():
    parser = argparse.ArgumentParser(description="通过串口把程序送到 EGo1 板子上运行，不用 Vivado")
    parser.add_argument("port", help="板子的串口，例如 COM3 或 /dev/ttyUSB0")
    parser.add_argument("program", help="c/<名字>、unified/<名字>，或者一个 .bin 文件")
    parser.add_argument("--terminal", action="store_true", help="送完以后当串口终端用（printf 的输出显示在这里）")
    args = parser.parse_args()

    try:
        import serial
    except ImportError:
        sys.exit("缺少 pyserial：pip install pyserial")

    try:
        path = find_image(args.program)
        image = path.read_bytes()
        with serial.Serial(args.port, BAUD, timeout=0.05) as port:
            start = time.monotonic()
            load(port, image)
            print(f"{path.name}：{len(image)} 字节，{time.monotonic() - start:.1f} 秒，已经在板子上运行")
            if args.terminal:
                terminal(port)
    except LoadError as e:
        sys.exit(str(e))
    except serial.SerialException as e:
        sys.exit(f"串口出错：{e}")


if __name__ == "__main__":
    main()

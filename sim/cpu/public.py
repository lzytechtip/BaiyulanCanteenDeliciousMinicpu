"""Run the four SI100B programs directly from the unmodified Logisim starter ZIP."""
import csv
import io
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile


def run(exe, archive):
    with zipfile.ZipFile(archive) as z, tempfile.TemporaryDirectory() as tmp:
        rows = list(csv.DictReader(io.StringIO(z.read("reference-output.csv").decode("utf-8-sig"))))
        for name in ("01_arithmetic", "02_memory_offset", "03_jump_label", "mini_cpu_all"):
            lines = z.read(f"programs/{name}.logisim.hex").decode().splitlines()
            words = []
            for line in lines[1:]:
                if not line.strip():
                    continue
                offset, data = line.split(":")
                if int(offset, 16) != len(words):
                    raise ValueError(f"Non-contiguous ROM in {name}")
                words.extend(data.split())
            code = Path(tmp) / f"{name}.hex"
            expected = Path(tmp) / f"{name}.expected"
            code.write_text("\n".join(words) + "\n", encoding="ascii")
            expected.write_text("".join(
                f"{row['address']} {row['DMEM']}\n" for row in rows if row["program"] == name
            ), encoding="ascii")
            subprocess.run([exe, code, expected], check=True)


if __name__ == "__main__":
    run(*sys.argv[1:])

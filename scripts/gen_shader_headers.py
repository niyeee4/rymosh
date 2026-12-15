#!/usr/bin/env python3
"""Convert RIFE GLSL compute shaders into C hex arrays (same idea as
generate_shader_comp_header.cmake from rife-ncnn-vulkan)."""
import pathlib
import re
import sys

src_dir = pathlib.Path(sys.argv[1])
out_dir = pathlib.Path(sys.argv[2])
out_dir.mkdir(parents=True, exist_ok=True)

for comp in sorted(src_dir.glob("*.comp")):
    text = comp.read_text(encoding="utf-8")
    idx = text.find("#version")
    if idx < 0:
        continue
    text = text[idx:]
    text = re.sub(r"\n +", "\n", text)
    data = text.encode("utf-8")
    hexes = ",".join(f"0x{b:02x}" for b in data)
    name = comp.stem
    (out_dir / f"{name}.comp.hex.h").write_text(
        f"static const char {name}_comp_data[] = {{{hexes}}};\n", encoding="utf-8"
    )
    print(f"generated {name}.comp.hex.h ({len(data)} bytes)")

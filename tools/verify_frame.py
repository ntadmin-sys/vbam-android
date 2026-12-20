#!/usr/bin/env python3
"""校验 vbamcli 导出的 PPM：是否纯色，以及是否接近期望颜色。

用法: python3 tools/verify_frame.py frame.ppm [--expect-red]
"""
import sys


def load_ppm(path):
    data = open(path, "rb").read()
    # 头部: P6\n<宽> <高>\n255\n
    fields, offset = [], 3
    while len(fields) < 3:
        end = data.index(b"\n", offset)
        fields += data[offset:end].split()
        offset = end + 1
    w, h = int(fields[0]), int(fields[1])
    return w, h, data[offset:]


def main():
    path = sys.argv[1]
    expect_red = "--expect-red" in sys.argv
    w, h, px = load_ppm(path)
    assert len(px) >= w * h * 3, f"像素数据不足: {len(px)} < {w * h * 3}"

    colors = {px[i:i + 3] for i in range(0, w * h * 3, 3)}
    if expect_red:
        assert len(colors) == 1, f"期望纯色画面，实际 {len(colors)} 种颜色"
        r, g, b = next(iter(colors))
        assert r > 200 and g < 40 and b < 40, f"期望红屏，实际 {(r, g, b)}"
        print(f"OK {w}x{h} 纯色红屏 rgb={(r, g, b)}")
    else:
        print(f"OK {w}x{h} 帧已生成，{len(colors)} 种颜色")


if __name__ == "__main__":
    main()

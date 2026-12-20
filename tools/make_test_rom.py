#!/usr/bin/env python3
"""生成一个最小 GBA ROM，用于 CI 冒烟测试：mode 3 全屏红。

不依赖任何外部测试 ROM，纯 ARM 指令拼装，输出 256 KiB。
用法: python3 tools/make_test_rom.py out.gba

验证方式（无需 Android SDK）：
    ./native/build/vbamcli out.gba 20 frame.ppm
    PPM 中每个像素应为 (248,0,0) 左右（色彩校正后略有偏差）
"""
import struct
import sys

ROM_SIZE = 256 * 1024
PROG_OFFSET = 0xC0
PALETTE_RED_HALFWORD = 0x001F               # 15bit 红
VRAM = 0x06000000
VRAM_HALFWORDS = 240 * 160                  # 38400


def _rol8(value: int, bits: int) -> int:
    value &= 0xFFFFFFFF
    bits %= 32
    return ((value << bits) | (value >> (32 - bits))) & 0xFFFFFFFF


def _ror8(value: int, bits: int) -> int:
    bits %= 32
    if bits == 0:
        return value & 0xFFFFFFFF
    return ((value >> bits) | (value << (32 - bits))) & 0xFFFFFFFF


def mov_imm(rd: int, value: int) -> int:
    """mov rd, #value —— 只支持 8 位立即数经偶数字节旋转能表示的值。"""
    value &= 0xFFFFFFFF
    for rot in range(16):
        imm8 = _rol8(value, 2 * rot) & 0xFF
        if _ror8(imm8, 2 * rot) == value:
            return 0xE3A00000 | (rd << 12) | (rot << 8) | imm8
    raise ValueError(f"无法用立即数表示: {value:#x}")


def encode() -> list[int]:
    """返回从 PROG_OFFSET 开始依次执行的指令。"""
    reg0, reg1, reg2, reg3, reg4 = 0, 1, 2, 3, 4
    code = [
        # DISPCNT(0x04000000) = 0x0403 -> mode 3 + BG2 使能（缺 BG2 位就只会显示黑屏）
        mov_imm(reg0, 0x04000000),
        mov_imm(reg2, 0x0400),               # BG2 enable
        0xE3822003,                          # orr r2, r2, #3（mode 3）
        0xE1C020B0,                          # strh r2, [r0]
        # 用 0x001F 填满 VRAM 前 38400 个半字
        mov_imm(reg1, VRAM),
        mov_imm(reg2, VRAM_HALFWORDS),
        mov_imm(reg4, PALETTE_RED_HALFWORD),
        0xE0C140B2,                          # strh r4, [r1], #2（post-index 写回）
        0xE2522001,                          # subs r2, r2, #1
    ]
    # bne 回到 strh：offset = (target - (pc)) / 4
    strh_index = len(code) - 3
    bne_addr_index = len(code)
    offset = (strh_index - (bne_addr_index + 2)) & 0x00FFFFFF
    code.append(0x1A000000 | offset)         # bne
    code.append(0xEAFFFFFE)                  # b .  （停机）
    return code


def build() -> bytes:
    rom = bytearray(ROM_SIZE)

    # 0x00: b 0xC0  —— offset = (0xC0 - 0x08) / 4
    rom[0:4] = struct.pack("<I", 0xEA000000 | (((PROG_OFFSET - 0x08) // 4) & 0x00FFFFFF))

    # 卡带头：标题 / 游戏码 / 厂商
    rom[0xA0:0xAC] = b"COLORTEST\x00\x00\x00"
    rom[0xAC:0xB0] = b"CTST"
    rom[0xB0:0xB2] = b"01"

    for i, ins in enumerate(encode()):
        off = PROG_OFFSET + i * 4
        rom[off:off + 4] = struct.pack("<I", ins)

    # 头部校验和：0xBD = -(sum(0xA0..0xBC) + 0x19) & 0xFF
    rom[0xBD] = (-(sum(rom[0xA0:0xBD]) + 0x19)) & 0xFF
    return bytes(rom)


if __name__ == "__main__":
    out = sys.argv[1] if len(sys.argv) > 1 else "test.gba"
    data = build()
    with open(out, "wb") as f:
        f.write(data)
    print(f"wrote {out} ({len(data)} bytes, {len(encode())} instructions)")

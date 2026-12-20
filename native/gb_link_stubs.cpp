// libretro 配置下核心把 GB 电量读写和 IPS 补丁挂在 #if !defined(__LIBRETRO__) 里，
// 而联机模块（linkButtons.cpp）无条件引用它们。GBA 联机不需要这三样，
// 这里补上最小实现让链接器通过，行为是「没有电量数据 / 不打补丁」。
#include "core/gb/gb.h"

#if defined(__LIBRETRO__)

std::vector<uint8_t> GB::gbGetBattery()
{
    return {};
}

bool GB::gbSetBattery(const std::vector<uint8_t>&)
{
    return false;
}

bool GB::gbApplyPatch(const char*)
{
    return false;
}

#endif

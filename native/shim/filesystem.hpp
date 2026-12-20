#pragma once
// fork 里的 SFML 补丁版按 "filesystem.hpp" 引 ghc::filesystem，而那个头在
// third_party/include/ghc/ 下没有同名转发文件；这里补一个，避免改 submodule。
#include <ghc/filesystem.hpp>

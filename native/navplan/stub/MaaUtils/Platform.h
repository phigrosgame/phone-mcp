#pragma once
#include <filesystem>
#include <string>
#define MAA_NS maa
namespace maa { inline std::string path_to_utf8_string(const std::filesystem::path& p){return p.string();} inline std::filesystem::path path(const std::string& s){return std::filesystem::path(s);} }

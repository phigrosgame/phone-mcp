#pragma once
#include <iostream>
struct NullLog { template<class T> NullLog& operator<<(const T&){return *this;} };
#define LogWarn NullLog()
#define LogInfo NullLog()
#define LogError NullLog()
#define LogDebug NullLog()
#define LogTrace NullLog()
#define VAR(x) ""

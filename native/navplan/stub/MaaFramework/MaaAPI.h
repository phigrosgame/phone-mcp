#pragma once
struct MaaContext; struct MaaTasker;
inline MaaTasker* MaaContextGetTasker(MaaContext*){return nullptr;}
inline bool MaaTaskerStopping(MaaTasker*){return false;}

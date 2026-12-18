# libnavplan.so

Static arm64 program (not a real library; named .so so Android installs it executable in nativeLibraryDir).
Route planner = MaaEnd's navmesh code, AGPL-3.0: https://github.com/MaaEnd/MaaEnd at 70334d8676633a5b2d911e215f42b439ae202428,
agent/cpp-algo/source/Navmesh/*.cpp, unchanged. navplan.cpp is our stdin/stdout front end; stub/ replaces MaaFramework/MaaUtils bits.
Data: MaaEnd-AI 8fb78b9a6f7e39fc8e3b396b58d47b3404947090 map/navmesh/* (downloaded by the app at run time).

Build (container): zig from PyPI `ziglang`, zlib 1.3.1 source, meojson headers (inc/meojson -> meojson/include):
  zig cc  -target aarch64-linux-musl -O2 -c zlib/*.c (adler32 crc32 inffast inflate inftrees zutil deflate trees gzlib gzread gzwrite gzclose uncompr compress)
  zig c++ -target aarch64-linux-musl -std=c++20 -O2 -Istub -Iinc -I<Navmesh> -Izlib -c <Navmesh>/*.cpp navplan.cpp
  zig c++ -target aarch64-linux-musl -static -O2 -s *.o -o libnavplan.so
Protocol: argv base.nav.gz nogo.json; prints {"ready":true}; then per line
  "zone sx sy gx gy floor_y deck_y n cx cy r ..." (heights -1e30 = none) or "warm zone" -> one JSON line.

cmake_minimum_required(VERSION 3.28.3)
project(millstone_smoke LANGUAGES C)

add_library(millstone_smoke SHARED native_smoke.c)
set_target_properties(millstone_smoke PROPERTIES
    C_STANDARD 99
    C_STANDARD_REQUIRED YES
    C_EXTENSIONS NO
    C_VISIBILITY_PRESET hidden
)
target_compile_options(millstone_smoke PRIVATE -Wall -Wextra -Wpedantic -Werror)

set(LUA_SOURCE_DIR vendor/lua-5.4.9/src)
set(LUA_SOURCES
    lapi.c lcode.c lctype.c ldebug.c ldo.c ldump.c lfunc.c lgc.c llex.c lmem.c
    lobject.c lopcodes.c lparser.c lstate.c lstring.c ltable.c ltm.c lundump.c lvm.c
    lzio.c lauxlib.c lbaselib.c lmathlib.c lstrlib.c ltablib.c lutf8lib.c
)
list(TRANSFORM LUA_SOURCES PREPEND "${LUA_SOURCE_DIR}/")
add_library(millstone_lua_core STATIC ${LUA_SOURCES})
set_target_properties(millstone_lua_core PROPERTIES
    C_STANDARD 99 C_STANDARD_REQUIRED YES C_EXTENSIONS NO
    POSITION_INDEPENDENT_CODE YES C_VISIBILITY_PRESET hidden
)
target_include_directories(millstone_lua_core PUBLIC ${LUA_SOURCE_DIR})

add_library(millstone_lua SHARED lua_bridge.c)
set_target_properties(millstone_lua PROPERTIES
    C_STANDARD 99 C_STANDARD_REQUIRED YES C_EXTENSIONS NO C_VISIBILITY_PRESET hidden
)
target_compile_definitions(millstone_lua PRIVATE _POSIX_C_SOURCE=200809L)
target_compile_options(millstone_lua PRIVATE -Wall -Wextra -Wpedantic -Werror)
target_link_libraries(millstone_lua PRIVATE millstone_lua_core m)

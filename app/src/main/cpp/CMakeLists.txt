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

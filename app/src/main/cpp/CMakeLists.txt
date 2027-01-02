cmake_minimum_required(VERSION 3.22.1)
project(daleel_rar_native LANGUAGES C CXX)

set(CMAKE_POSITION_INDEPENDENT_CODE ON)
find_package(Threads REQUIRED)

# Pinned official RARLAB UnRAR 7.3.3 source is vendored in ./unrar.
# See UNRAR-NOTICE.txt and unrar/upstream.json for source origin and license.
set(UNRAR_DIR "${CMAKE_CURRENT_SOURCE_DIR}/unrar")
if(NOT EXISTS "${UNRAR_DIR}/dll.cpp" OR NOT EXISTS "${UNRAR_DIR}/license.txt")
    message(FATAL_ERROR "Vendored RARLAB UnRAR source is incomplete.")
endif()

set(UNRAR_SOURCES
    rar.cpp strlist.cpp strfn.cpp pathfn.cpp smallfn.cpp global.cpp file.cpp filefn.cpp filcreat.cpp
    archive.cpp arcread.cpp unicode.cpp system.cpp crypt.cpp crc.cpp rawread.cpp encname.cpp
    resource.cpp match.cpp timefn.cpp rdwrfn.cpp consio.cpp options.cpp errhnd.cpp rarvm.cpp secpassword.cpp
    rijndael.cpp getbits.cpp sha1.cpp sha256.cpp blake2s.cpp hash.cpp extinfo.cpp extract.cpp volume.cpp
    list.cpp find.cpp unpack.cpp headers.cpp threadpool.cpp rs16.cpp cmddata.cpp ui.cpp largepage.cpp
    filestr.cpp scantree.cpp dll.cpp qopen.cpp
)
list(TRANSFORM UNRAR_SOURCES PREPEND "${UNRAR_DIR}/")

add_library(unrar_core STATIC ${UNRAR_SOURCES})
target_include_directories(unrar_core PUBLIC "${UNRAR_DIR}")
target_compile_features(unrar_core PUBLIC cxx_std_17)
target_compile_definitions(unrar_core PRIVATE
    RARDLL
    RAR_SMP
    _FILE_OFFSET_BITS=64
    _LARGEFILE_SOURCE
)
target_compile_options(unrar_core PRIVATE
    -fPIC
    -Wno-logical-op-parentheses
    -Wno-switch
    -Wno-dangling-else
)
target_link_libraries(unrar_core PUBLIC Threads::Threads)


# Microsoft InflateLib v1.0.0 (MIT): native Deflate64 decoder.
set(INFLATELIB_DIR "${CMAKE_CURRENT_SOURCE_DIR}/inflatelib")
add_library(inflatelib STATIC "${INFLATELIB_DIR}/lib/bitstream.c" "${INFLATELIB_DIR}/lib/huffman_tree.c" "${INFLATELIB_DIR}/lib/inflate.c" "${INFLATELIB_DIR}/lib/window.c")
target_include_directories(inflatelib PUBLIC "${INFLATELIB_DIR}/include")
target_include_directories(inflatelib PRIVATE "${INFLATELIB_DIR}/lib")
target_compile_features(inflatelib PUBLIC c_std_11)
set_target_properties(inflatelib PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_compile_options(inflatelib PRIVATE -Wall -Wextra)

add_library(rar_native SHARED native_rar_extractor.cpp native_zip_extractor.cpp)
target_include_directories(rar_native PRIVATE "${UNRAR_DIR}")
target_compile_features(rar_native PRIVATE cxx_std_17)
target_compile_definitions(rar_native PRIVATE _FILE_OFFSET_BITS=64 _LARGEFILE_SOURCE)
target_compile_options(rar_native PRIVATE -Wall -Wextra -Wno-unused-parameter -Werror=return-type)
find_library(log-lib log)
find_library(z-lib z)
target_link_libraries(rar_native PRIVATE unrar_core inflatelib ${log-lib} ${z-lib} Threads::Threads)

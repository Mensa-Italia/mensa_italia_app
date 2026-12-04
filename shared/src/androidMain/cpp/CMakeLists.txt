cmake_minimum_required(VERSION 3.22.1)
project(mensaarchive C)

# libarchive ridotta alla lettura dei RAR: vedi shared/src/nativeInterop/libarchive/README.md
set(LA_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../nativeInterop/libarchive)

set(MENSA_ARCHIVE_SOURCES
    archive_acl archive_blake2s_ref archive_blake2sp_ref archive_check_magic
    archive_crc32 archive_entry archive_entry_sparse archive_entry_xattr
    archive_options archive_ppmd7 archive_random archive_rb archive_read
    archive_read_add_passphrase archive_read_open_filename
    archive_read_set_options archive_read_support_format_rar
    archive_read_support_format_rar5 archive_string archive_string_sprintf
    archive_time archive_util archive_virtual)

set(SOURCES ${LA_DIR}/mensa_archive.c mensa_archive_jni.c)
foreach(name ${MENSA_ARCHIVE_SOURCES})
    list(APPEND SOURCES ${LA_DIR}/libarchive/${name}.c)
endforeach()

add_library(mensaarchive SHARED ${SOURCES})
# android_lf.h (da contrib/android): file oltre i 2 GB anche sui 32 bit.
target_include_directories(mensaarchive PRIVATE ${LA_DIR} ${LA_DIR}/libarchive ${LA_DIR}/android)
target_compile_definitions(mensaarchive PRIVATE
    PLATFORM_CONFIG_H="mensa_config.h"
    LIBARCHIVE_STATIC
    _GNU_SOURCE)
# Codice di terzi copiato com'e': i suoi warning non sono affar nostro.
# -g0 e -s: AGP non spoglia le .so di un modulo libreria se l'app non ha
# ndkVersion, e i simboli di debug quintuplicavano il peso (147 KB -> 900 KB).
target_compile_options(mensaarchive PRIVATE -w -O2 -g0 -ffunction-sections -fdata-sections -fvisibility=hidden)
target_link_options(mensaarchive PRIVATE -s -Wl,--gc-sections -Wl,-z,max-page-size=16384)
target_link_libraries(mensaarchive PRIVATE z)

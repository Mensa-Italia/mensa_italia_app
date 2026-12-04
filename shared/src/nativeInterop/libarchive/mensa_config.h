/* Configurazione minima di libarchive per l'app Mensa: solo lettura RAR/RAR5,
 * nessuna libreria esterna. Vale per Android (bionic) e per le piattaforme Apple. */
#ifndef MENSA_LIBARCHIVE_CONFIG_H
#define MENSA_LIBARCHIVE_CONFIG_H

#define HAVE_CTYPE_H 1
#define HAVE_DIRENT_H 1
#define HAVE_EILSEQ 1
#define HAVE_ERRNO_H 1
#define HAVE_FCNTL 1
#define HAVE_FCNTL_H 1
#define HAVE_FSTAT 1
#define HAVE_FSEEKO 1
#define HAVE_GMTIME_R 1
#define HAVE_INTMAX_T 1
#define HAVE_UINTMAX_T 1
#define HAVE_INTTYPES_H 1
#define HAVE_LIMITS_H 1
#define HAVE_LOCALE_H 1
#define HAVE_LOCALTIME_R 1
#define HAVE_LONG_LONG_INT 1
#define HAVE_UNSIGNED_LONG_LONG 1
#define HAVE_UNSIGNED_LONG_LONG_INT 1
#define HAVE_LSTAT 1
#define HAVE_MBRTOWC 1
#define HAVE_MEMMOVE 1
#define HAVE_MEMSET 1
#define HAVE_SETLOCALE 1
#define HAVE_STDARG_H 1
#define HAVE_STDINT_H 1
#define HAVE_STDLIB_H 1
#define HAVE_STRCHR 1
#define HAVE_STRDUP 1
#define HAVE_STRERROR 1
#define HAVE_STRERROR_R 1
#define HAVE_STRINGS_H 1
#define HAVE_STRING_H 1
#define HAVE_STRRCHR 1
#define HAVE_SYS_PARAM_H 1
#define HAVE_SYS_STAT_H 1
#define HAVE_SYS_TIME_H 1
#define HAVE_SYS_TYPES_H 1
#define HAVE_TIME_H 1
#define HAVE_TIMEGM 1
#define HAVE_TZSET 1
#define HAVE_UNISTD_H 1
#define HAVE_VPRINTF 1
#define HAVE_WCHAR_H 1
#define HAVE_WCHAR_T 1
#define HAVE_WCRTOMB 1
#define HAVE_WCSCMP 1
#define HAVE_WCSCPY 1
#define HAVE_WCSLEN 1
#define HAVE_WCTOMB 1
#define HAVE_WCTYPE_H 1
#define HAVE_WMEMCMP 1
#define HAVE_WMEMCPY 1
#define HAVE_WMEMMOVE 1
#define HAVE_ARC4RANDOM_BUF 1
#define HAVE_DECL_SIZE_MAX 1
#define HAVE_DECL_SSIZE_MAX 1
#define HAVE_DECL_INT32_MAX 1
#define HAVE_DECL_INT32_MIN 1
#define HAVE_DECL_INT64_MAX 1
#define HAVE_DECL_INT64_MIN 1
#define HAVE_DECL_INTMAX_MAX 1
#define HAVE_DECL_INTMAX_MIN 1
#define HAVE_DECL_UINT32_MAX 1
#define HAVE_DECL_UINT64_MAX 1
#define HAVE_DECL_UINTMAX_MAX 1
#define HAVE_DECL_STRERROR_R 1
#define HAVE_STRUCT_TM_TM_GMTOFF 1
#define HAVE_ZLIB_H 1
#define HAVE_LIBZ 1
#define SIZEOF_WCHAR_T 4
#define STDC_HEADERS 1

#if defined(__ANDROID__)
/* bionic con _GNU_SOURCE: strerror_r restituisce char*. Il set di caratteri
 * corrente libarchive lo sa da solo: su bionic e' sempre UTF-8. */
#define STRERROR_R_CHAR_P 1
#endif

#if defined(__APPLE__)
/* Il set di caratteri corrente si chiede a nl_langinfo(CODESET), che segue il
 * locale del thread (vedi mensa_archive.c): senza, libarchive non sa in cosa
 * convertire i nomi UTF-16 dei RAR4 e li perde. */
#define HAVE_LANGINFO_H 1
#define HAVE_NL_LANGINFO 1
#endif

#define HAVE_STRUCT_STAT_ST_MTIMESPEC_TV_NSEC 0
#if defined(__APPLE__)
#undef HAVE_STRUCT_STAT_ST_MTIMESPEC_TV_NSEC
#define HAVE_STRUCT_STAT_ST_MTIMESPEC_TV_NSEC 1
#else
#define HAVE_STRUCT_STAT_ST_MTIM_TV_NSEC 1
#endif

#endif

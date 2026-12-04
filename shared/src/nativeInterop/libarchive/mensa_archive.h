#ifndef MENSA_ARCHIVE_H
#define MENSA_ARCHIVE_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Un lettore di archivi RAR (v4 e v5) sopra libarchive, ridotto a quel che
 * serve all'app: aprire, scorrere le voci, leggerne i byte, chiudere.
 * I nomi escono sempre in UTF-8. */
typedef struct mensa_archive mensa_archive;

enum {
    MENSA_ENTRY_FILE = 1,
    MENSA_ENTRY_DIRECTORY = 2,
    MENSA_ENTRY_OTHER = 3
};

/* NULL se non e' un RAR leggibile; il motivo finisce in `error` (se c'e' spazio). */
mensa_archive *mensa_archive_open(const char *path, char *error, size_t error_size);

/* 1 = voce pronta (nome, tipo, dimensione, cifratura), 0 = fine, -1 = errore. */
int mensa_archive_next(mensa_archive *archive, const char **name, int *type, int64_t *size, int *encrypted);

/* Byte letti della voce corrente: 0 a fine voce, -1 in caso di errore. */
int64_t mensa_archive_read(mensa_archive *archive, void *buffer, size_t length);

/* L'ultimo errore di libarchive, o "". */
const char *mensa_archive_error(mensa_archive *archive);

void mensa_archive_close(mensa_archive *archive);

#ifdef __cplusplus
}
#endif

#endif

#include "mensa_archive.h"

#include <locale.h>
#include <stdlib.h>
#include <string.h>
#if defined(__APPLE__)
#include <xlocale.h>
#endif

#include "archive.h"
#include "archive_entry.h"

struct mensa_archive {
    struct archive *archive;
    locale_t utf8;
};

/*
 * libarchive converte i nomi dei RAR (UTF-16 nei RAR4) nel set di caratteri
 * del locale corrente. Nel processo di un'app quel locale e' "C", cioe'
 * ASCII: ogni nome accentato andava perso. Il locale UTF-8 si mette solo sul
 * thread che sta leggendo, per la durata della chiamata, e poi si rimette
 * quello di prima: niente di globale cambia per il resto dell'app.
 */
static locale_t utf8_locale(void) {
    static const char *const names[] = { "C.UTF-8", "UTF-8", "en_US.UTF-8" };
    for (size_t i = 0; i < sizeof(names) / sizeof(names[0]); i++) {
        locale_t loc = newlocale(LC_CTYPE_MASK, names[i], (locale_t)0);
        if (loc != (locale_t)0) return loc;
    }
    return (locale_t)0;
}

#define WITH_UTF8(a, body)                                            \
    do {                                                              \
        locale_t previous_ = (a)->utf8 ? uselocale((a)->utf8) : (locale_t)0; \
        body;                                                         \
        if ((a)->utf8) uselocale(previous_);                          \
    } while (0)

static void copy_error(char *error, size_t size, const char *message) {
    if (error == NULL || size == 0) return;
    strncpy(error, message ? message : "", size - 1);
    error[size - 1] = '\0';
}

mensa_archive *mensa_archive_open(const char *path, char *error, size_t error_size) {
    mensa_archive *m = calloc(1, sizeof(*m));
    if (m == NULL) {
        copy_error(error, error_size, "memoria esaurita");
        return NULL;
    }
    m->utf8 = utf8_locale();
    m->archive = archive_read_new();
    if (m->archive == NULL) {
        copy_error(error, error_size, "archive_read_new");
        mensa_archive_close(m);
        return NULL;
    }
    archive_read_support_format_rar(m->archive);
    archive_read_support_format_rar5(m->archive);
    int rc;
    WITH_UTF8(m, rc = archive_read_open_filename(m->archive, path, 64 * 1024));
    if (rc != ARCHIVE_OK) {
        copy_error(error, error_size, archive_error_string(m->archive));
        mensa_archive_close(m);
        return NULL;
    }
    return m;
}

int mensa_archive_next(mensa_archive *m, const char **name, int *type, int64_t *size, int *encrypted) {
    struct archive_entry *entry = NULL;
    int rc;
    const char *utf8 = NULL;
    WITH_UTF8(m, {
        rc = archive_read_next_header(m->archive, &entry);
        /* ARCHIVE_WARN arriva anche solo per un nome non convertibile: la
         * voce e' comunque leggibile. */
        if (rc == ARCHIVE_OK || rc == ARCHIVE_WARN) utf8 = archive_entry_pathname_utf8(entry);
    });
    if (rc == ARCHIVE_EOF) return 0;
    if (rc != ARCHIVE_OK && rc != ARCHIVE_WARN) return -1;

    *name = utf8 ? utf8 : "";
    switch (archive_entry_filetype(entry)) {
        case AE_IFREG: *type = MENSA_ENTRY_FILE; break;
        case AE_IFDIR: *type = MENSA_ENTRY_DIRECTORY; break;
        default: *type = MENSA_ENTRY_OTHER; break;
    }
    *size = archive_entry_size_is_set(entry) ? (int64_t)archive_entry_size(entry) : -1;
    *encrypted = archive_entry_is_data_encrypted(entry) ? 1 : 0;
    return 1;
}

int64_t mensa_archive_read(mensa_archive *m, void *buffer, size_t length) {
    la_ssize_t n;
    WITH_UTF8(m, n = archive_read_data(m->archive, buffer, length));
    return n < 0 ? -1 : (int64_t)n;
}

const char *mensa_archive_error(mensa_archive *m) {
    const char *message = m ? archive_error_string(m->archive) : NULL;
    return message ? message : "";
}

void mensa_archive_close(mensa_archive *m) {
    if (m == NULL) return;
    if (m->archive) archive_read_free(m->archive);
    if (m->utf8) freelocale(m->utf8);
    free(m);
}

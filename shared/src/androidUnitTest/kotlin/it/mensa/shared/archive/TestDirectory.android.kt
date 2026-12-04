package it.mensa.shared.archive

import java.nio.file.Files

internal actual fun newTestDirectory(): String = Files.createTempDirectory("archive").toFile().absolutePath

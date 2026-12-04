package it.mensa.shared.archive

import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

internal actual fun newTestDirectory(): String =
    (NSTemporaryDirectory().trimEnd('/') + "/archive-" + NSUUID().UUIDString).also { LocalFs.mkdirs(it) }

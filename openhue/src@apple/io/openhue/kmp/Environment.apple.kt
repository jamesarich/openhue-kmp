@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package io.openhue.kmp

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfFile

internal actual fun getenv(name: String): String? = platform.posix.getenv(name)?.toKString()

internal actual fun readTextFile(path: String): String =
    NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)
        ?: throw IllegalArgumentException("cannot read the file named by the environment")

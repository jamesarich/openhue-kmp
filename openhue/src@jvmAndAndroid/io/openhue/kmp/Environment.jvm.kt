package io.openhue.kmp

import java.io.File

internal actual fun getenv(name: String): String? = System.getenv(name)

internal actual fun readTextFile(path: String): String = File(path).readText()

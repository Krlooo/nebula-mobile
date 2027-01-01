package io.github.krlooo.nebula

/** Release builds have no test mode. */
internal val testModeFactory: (() -> TestMode)? = null

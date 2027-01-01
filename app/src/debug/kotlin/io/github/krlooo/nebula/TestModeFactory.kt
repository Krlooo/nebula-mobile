package io.github.krlooo.nebula

import io.github.krlooo.nebula.fixtures.FixtureProviders
import io.github.krlooo.nebula.net.Provider
import java.io.Closeable

class FixtureTestMode(val providers: FixtureProviders = FixtureProviders(generated = true)) : TestMode, Closeable by providers {
    override val policy get() = providers.policy
    override val trust get() = providers.trust
    override val binding get() = providers.binding
    override val keys = mapOf(
        Provider.ALLDEBRID to FixtureProviders.ALLDEBRID_KEY,
        Provider.TORBOX to FixtureProviders.TORBOX_TOKEN,
        Provider.ONEFICHIER to FixtureProviders.FICHIER_KEY,
    )
}

internal val testModeFactory: (() -> TestMode)? = { FixtureTestMode() }

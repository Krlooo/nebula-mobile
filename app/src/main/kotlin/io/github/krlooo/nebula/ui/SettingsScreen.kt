package io.github.krlooo.nebula.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.krlooo.nebula.R
import io.github.krlooo.nebula.UiState
import io.github.krlooo.nebula.net.Provider
import io.github.krlooo.nebula.policy.RateChoice

@Composable
internal fun SettingsScreen(
    state: UiState,
    back: () -> Unit,
    onRate: (RateChoice) -> Unit,
    background: Background,
    onConnect: (Provider) -> Unit,
    onRemove: (Provider) -> Unit,
) {
    var removing by remember { mutableStateOf<Provider?>(null) }
    Screen(back = back, backLabel = stringResource(R.string.home_title)) {
        Title(stringResource(R.string.settings))
        Section(stringResource(R.string.rate_title))
        Column(Modifier.selectableGroup()) {
            for (rate in RateChoice.entries) {
                Row(
                    Modifier.fillMaxWidth()
                        .selectable(rate == state.rate, role = Role.RadioButton) { onRate(rate) }
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(rate == state.rate, onClick = null)
                    Text(stringResource(rate.label()), Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        Body(stringResource(R.string.rate_note))
        Section(stringResource(R.string.settings_background))
        BackgroundSwitch(background)
        Section(stringResource(R.string.settings_accounts))
        for (provider in Provider.entries) {
            val name = stringResource(provider.label())
            val connected = provider in state.connected
            Entry(
                name,
                stringResource(if (connected) R.string.account_connected else R.string.account_disconnected),
            ) { if (connected) removing = provider else onConnect(provider) }
        }
    }
    removing?.let { provider ->
        Confirm(
            stringResource(R.string.account_remove_title, stringResource(provider.label())),
            stringResource(R.string.account_remove_body),
            stringResource(R.string.account_remove),
            stringResource(R.string.cancel),
            { onRemove(provider) },
            { removing = null },
        )
    }
}

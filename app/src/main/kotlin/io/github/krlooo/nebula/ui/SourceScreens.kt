package io.github.krlooo.nebula.ui

import android.view.View
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.krlooo.nebula.LibraryState
import io.github.krlooo.nebula.R
import io.github.krlooo.nebula.data.Reason
import io.github.krlooo.nebula.net.Provider
import io.github.krlooo.nebula.policy.NetworkKind
import io.github.krlooo.nebula.policy.NetworkSnapshot
import io.github.krlooo.nebula.provider.LibraryFile
import io.github.krlooo.nebula.provider.LibraryFolder

@Composable
internal fun SourceScreen(connected: Set<Provider>, back: () -> Unit, onSource: (Provider) -> Unit, onConnect: (Provider) -> Unit) {
    @Composable
    fun account(provider: Provider, onClick: (() -> Unit)?) = Entry(
        stringResource(provider.label()),
        stringResource(if (provider in connected) R.string.connected else R.string.not_connected),
        onClick = onClick,
    )
    Screen(back = back, backLabel = stringResource(R.string.home_title)) {
        Title(stringResource(R.string.source_title))
        Section(stringResource(R.string.source_from))
        for (provider in listOf(Provider.ALLDEBRID, Provider.TORBOX)) {
            account(provider) { if (provider in connected) onSource(provider) else onConnect(provider) }
        }
        Section(stringResource(R.string.source_to))
        account(Provider.ONEFICHIER, { onConnect(Provider.ONEFICHIER) }.takeUnless { Provider.ONEFICHIER in connected })
    }
}

/** The typed key lives only in this composition: never in saved state. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun KeyScreen(provider: Provider, test: Boolean, back: () -> Unit, onSave: (String) -> Unit) {
    val name = stringResource(provider.label())
    var key by remember { mutableStateOf("") }
    val save = { if (test || key.isNotBlank()) onSave(key) }
    if (!test) Private()
    Screen(
        back = back,
        backLabel = stringResource(R.string.source_title),
        bottom = { Primary(stringResource(if (test) R.string.key_test_use else R.string.key_save), save) },
    ) {
        Title(stringResource(R.string.key_title, name))
        if (test) {
            Body(stringResource(R.string.key_test))
            return@Screen
        }
        // Keyboards are asked not to learn from the field; Compose has no option for it.
        InterceptPlatformTextInput({ request, next ->
            next.startInputMethod(
                PlatformTextInputMethodRequest { info ->
                    request.createInputConnection(info).also {
                        info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    }
                },
            )
        }) {
            OutlinedTextField(
                key,
                { key = it },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.key_label, name)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
                singleLine = true,
            )
        }
        Body(stringResource(R.string.key_storage))
        Body(
            if (provider == Provider.ONEFICHIER) {
                stringResource(R.string.key_sent_fichier)
            } else {
                stringResource(R.string.key_sent_source, name)
            },
        )
        Body(stringResource(R.string.key_where))
        Body(
            stringResource(
                when (provider) {
                    Provider.ALLDEBRID -> R.string.key_url_alldebrid
                    Provider.TORBOX -> R.string.key_url_torbox
                    Provider.ONEFICHIER -> R.string.key_url_onefichier
                },
            ),
        )
    }
}

/** No screenshots or recents preview, and no autofill, while this is composed. */
@Composable
private fun Private() {
    val window = LocalActivity.current?.window
    val view = LocalView.current
    DisposableEffect(window, view) {
        val autofill = view.importantForAutofill
        view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        window?.addFlags(FLAG_SECURE)
        onDispose {
            view.importantForAutofill = autofill
            window?.clearFlags(FLAG_SECURE)
        }
    }
}

@Composable
internal fun FilesScreen(
    library: LibraryState,
    back: () -> Unit,
    onFolder: (LibraryFolder) -> Unit,
    onFile: (LibraryFile) -> Unit,
    onReload: () -> Unit,
    onChangeKey: () -> Unit,
    onUseData: (NetworkSnapshot) -> Unit,
    wifiPanel: () -> Unit,
) {
    // key() and not an input: a restored value ignores inputs.
    var query by key(library.provider.name, library.path.lastOrNull()?.ref?.id) { rememberSaveable { mutableStateOf("") } }
    val page = library.page
    val folders = page?.folders.orEmpty().filter { it.name.contains(query.trim(), ignoreCase = true) }
    val files = page?.files.orEmpty().filter { it.name.contains(query.trim(), ignoreCase = true) }
    val empty = page != null && page.folders.isEmpty() && page.files.isEmpty()
    Screen(
        back = back,
        backLabel = library.path.dropLast(1).lastOrNull()?.name
            ?: stringResource(if (library.path.isEmpty()) R.string.source_title else library.provider.label()),
        scroll = false,
        bottom = {
            library.askData?.let { seen ->
                Primary(stringResource(R.string.wifi_settings), wifiPanel)
                Quiet(stringResource(R.string.files_use_data)) { onUseData(seen) }
            }
            if (library.error != null || empty) Primary(stringResource(R.string.files_retry), onReload)
            if (library.error == Reason.CREDENTIAL_REJECTED) Quiet(stringResource(R.string.files_change_key), onClick = onChangeKey)
        },
    ) {
        LazyColumn(Modifier.fillMaxWidth()) {
            item {
                Title(library.path.lastOrNull()?.name ?: stringResource(R.string.files_title, stringResource(library.provider.label())))
            }
            when {
                library.askData != null -> item {
                    Notice(
                        stringResource(
                            when (library.askData.kind) {
                                NetworkKind.ROAMING -> R.string.files_cost_roaming
                                NetworkKind.METERED_WIFI -> R.string.files_cost_metered
                                else -> R.string.files_cost_cellular
                            },
                        ),
                        stringResource(R.string.files_cost_body, stringResource(library.provider.label())),
                    )
                }
                library.loading -> item {
                    CircularProgressIndicator(Modifier.padding(vertical = 16.dp))
                    Body(stringResource(R.string.files_loading))
                }
                library.error != null -> item { Body(stringResource(library.error.text())) }
                empty -> item { Body(stringResource(R.string.files_empty)) }
                page != null -> {
                    item {
                        OutlinedTextField(
                            query,
                            { query = it },
                            Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.files_search)) },
                            singleLine = true,
                        )
                        val count = folders.size + files.size
                        Body(
                            if (count == 0) {
                                stringResource(R.string.files_no_match)
                            } else {
                                pluralStringResource(R.plurals.files_count, count, count)
                            },
                        )
                    }
                    items(folders) { folder ->
                        Entry(folder.name, stringResource(R.string.files_folder, sizeText(folder.size))) { onFolder(folder) }
                    }
                    items(files) { file ->
                        if (file.selectable) {
                            Entry(file.name, sizeText(file.size)) { onFile(file) }
                        } else {
                            Entry(file.name, stringResource(R.string.files_infected), onClick = null)
                        }
                    }
                    if (page.truncated) item { Body(stringResource(R.string.files_truncated)) }
                }
            }
        }
    }
}

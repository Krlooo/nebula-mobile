package io.github.krlooo.nebula.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.krlooo.nebula.R
import io.github.krlooo.nebula.session.BackgroundRefusal

internal data class Background(
    val on: Boolean,
    val refused: BackgroundRefusal?,
    val set: (Boolean) -> Unit,
    /** Called before a system screen covers the app, so that a run survives it. */
    val expectSystemScreen: () -> Unit,
)

/** The switch, with the notification permission asked only when the user turns it on. */
@Composable
internal fun BackgroundSwitch(background: Background) {
    val context = LocalContext.current
    // Whatever the answer, the session reads the real permission and says why it stays off.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { background.set(true) }
    SwitchRow(stringResource(R.string.background_title), stringResource(R.string.background_body), background.on) { on ->
        if (on && Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            background.expectSystemScreen()
            ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            background.set(on)
        }
    }
    when (background.refused) {
        null -> Unit
        BackgroundRefusal.SERVICE_REFUSED -> Body(stringResource(R.string.background_refused))
        BackgroundRefusal.NOTIFICATIONS_DENIED -> {
            Body(stringResource(R.string.background_denied))
            Quiet(stringResource(R.string.notification_settings)) {
                background.expectSystemScreen()
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            }
        }
    }
}

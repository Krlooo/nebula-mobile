package io.github.krlooo.nebula

import android.os.Bundle
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.krlooo.nebula.ui.NebulaTheme
import io.github.krlooo.nebula.ui.NebulaUi

class MainActivity : ComponentActivity() {
    // Created here so that the queue is opened, and recovered, with the first screen.
    private val model: MainViewModel by viewModels { MainViewModel.Factory }
    private val session get() = (application as NebulaApp).graph.session

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch {
            model.state.map { it.active != null }.distinctUntilChanged().collect { running ->
                if (running) window.addFlags(FLAG_KEEP_SCREEN_ON) else window.clearFlags(FLAG_KEEP_SCREEN_ON)
            }
        }
        setContent {
            NebulaTheme { NebulaUi(model) }
        }
    }

    override fun onStart() {
        super.onStart()
        session.onStart()
    }

    override fun onResume() {
        super.onResume()
        session.onResume()
    }

    override fun onStop() {
        session.onStop(isChangingConfigurations)
        super.onStop()
    }
}

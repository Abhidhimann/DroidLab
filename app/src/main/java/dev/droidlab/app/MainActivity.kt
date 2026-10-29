package dev.droidlab.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.droidlab.app.core.DebugHooks
import dev.droidlab.app.presentation.LabEffect
import dev.droidlab.app.presentation.LabIntent
import dev.droidlab.app.presentation.LabScreen
import dev.droidlab.app.presentation.LabViewModel
import dev.droidlab.app.ui.theme.DroidLabTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: LabViewModel by viewModels()

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            viewModel.onIntent(LabIntent.RefreshPermissions)
            // Denied twice: Android won't show the dialog again, so the only way back is Settings.
            if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
            ) {
                startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                )
            }
        }

    private fun setUp() {
        enableEdgeToEdge()
        setContent {
            DroidLabTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()
                LabScreen(state, viewModel::onIntent)
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.effects.collect(::handle)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugHooks.handle(this, intent)
        setUp()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        DebugHooks.handle(this, intent)
    }

    override fun onResume() {
        super.onResume()
        // The owner may have just changed a permission in Settings.
        viewModel.onIntent(LabIntent.RefreshPermissions)
    }

    private fun handle(effect: LabEffect) {
        when (effect) {
            is LabEffect.Toast -> Toast.makeText(this, effect.message, Toast.LENGTH_SHORT).show()
            is LabEffect.Launch -> try {
                startActivity(effect.intent)
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, "This phone has no such settings screen", Toast.LENGTH_SHORT).show()
            }
            LabEffect.RequestNotificationPermission -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

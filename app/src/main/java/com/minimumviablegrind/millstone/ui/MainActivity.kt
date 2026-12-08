package com.minimumviablegrind.millstone.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.minimumviablegrind.millstone.MillstoneApplication
import com.minimumviablegrind.millstone.R

class MainActivity : ComponentActivity() {
    private val viewModel by viewModels<LauncherViewModel> {
        (application as MillstoneApplication).launcherViewModelFactory
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val nativeState by viewModel.nativeState.collectAsStateWithLifecycle()
            val colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = colorScheme) {
                LauncherScreen(nativeState)
            }
        }
    }
}

@Composable
private fun LauncherScreen(nativeState: NativeCheckState) {
    val status = when (nativeState) {
        NativeCheckState.Checking -> R.string.native_check_running
        NativeCheckState.Ready -> R.string.native_check_ready
        NativeCheckState.Unavailable -> R.string.native_check_unavailable
    }
    Scaffold { contentPadding ->
        Column(
            modifier = Modifier.fillMaxSize()
                .padding(contentPadding)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        ) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
            Text(stringResource(status), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

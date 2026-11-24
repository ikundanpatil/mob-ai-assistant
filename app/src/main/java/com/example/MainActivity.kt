package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import com.example.ai.configureAppCheck
import com.example.ui.MobApp
import com.example.viewmodel.MobViewModel

class MainActivity : ComponentActivity() {

    private lateinit var mobViewModel: MobViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check with launch intent before any UI, ViewModels, or AI calls
        configureAppCheck(this, intent)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        val factory = MobAppContainer.from(applicationContext).createViewModelFactory()
        mobViewModel = ViewModelProvider(this, factory)[MobViewModel::class.java]

        setContent {
            MobApp(viewModel = mobViewModel)
        }
    }
}

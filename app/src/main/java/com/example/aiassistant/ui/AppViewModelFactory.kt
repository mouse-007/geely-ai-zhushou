package com.example.aiassistant.ui

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.example.aiassistant.AppContainer

class AppViewModelFactory(
    private val app: Application,
    private val container: AppContainer,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = when {
        modelClass.isAssignableFrom(VoiceViewModel::class.java) -> VoiceViewModel(app, container) as T
        modelClass.isAssignableFrom(ChatViewModel::class.java) -> ChatViewModel(app, container) as T
        modelClass.isAssignableFrom(SettingsViewModel::class.java) -> SettingsViewModel(app, container) as T
        else -> throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}

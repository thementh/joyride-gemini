package com.example.ui

import androidx.lifecycle.ViewModel
import com.example.control.JoyrideSessionSnapshot
import com.example.control.JoyrideSessionStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class JoyrideScreen {
    Welcome,
    ControlsSetup,
    Home,
}

data class JoyrideUiState(
    val currentScreen: JoyrideScreen = JoyrideScreen.Welcome,
    val openedControlsFromHome: Boolean = false,
    val permissionNotice: String? = null,
)

class JoyrideViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(JoyrideUiState())
    val uiState: StateFlow<JoyrideUiState> = _uiState.asStateFlow()

    val sessionState: StateFlow<JoyrideSessionSnapshot> = JoyrideSessionStore.state

    fun onWelcomeContinue() {
        _uiState.update {
            it.copy(
                currentScreen = JoyrideScreen.ControlsSetup,
                openedControlsFromHome = false,
            )
        }
    }

    fun onControlsContinue() {
        _uiState.update {
            it.copy(
                currentScreen = JoyrideScreen.Home,
                openedControlsFromHome = false,
            )
        }
    }

    fun openControlsInfoFromHome() {
        _uiState.update {
            it.copy(
                currentScreen = JoyrideScreen.ControlsSetup,
                openedControlsFromHome = true,
            )
        }
    }

    fun navigateBackFromControls() {
        _uiState.update { state ->
            val target = if (state.openedControlsFromHome) {
                JoyrideScreen.Home
            } else {
                JoyrideScreen.Welcome
            }
            state.copy(currentScreen = target, openedControlsFromHome = false)
        }
    }

    fun showPermissionNotice(message: String) {
        _uiState.update { it.copy(permissionNotice = message) }
    }

    fun dismissPermissionNotice() {
        _uiState.update { it.copy(permissionNotice = null) }
    }
}

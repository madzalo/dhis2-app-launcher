package org.dhis2.mobile.login.main.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import org.dhis2.mobile.commons.extensions.launchUseCase
import org.dhis2.mobile.commons.extensions.withMinimumDuration
import org.dhis2.mobile.commons.network.NetworkStatusProvider
import org.dhis2.mobile.login.main.domain.model.LoginScreenState
import org.dhis2.mobile.login.main.domain.model.LoginScreenState.LegacyLogin
import org.dhis2.mobile.login.main.domain.model.LoginScreenState.OauthLogin
import org.dhis2.mobile.login.main.domain.model.ServerValidationResult
import org.dhis2.mobile.login.main.domain.usecase.GetInitialScreen
import org.dhis2.mobile.login.main.domain.usecase.ImportDatabase
import org.dhis2.mobile.login.main.domain.usecase.ValidateServer
import org.dhis2.mobile.login.main.ui.navigation.AppLinkNavigation
import org.dhis2.mobile.login.main.ui.navigation.Navigator
import org.dhis2.mobile.login.main.ui.state.DatabaseImportState
import org.dhis2.mobile.login.main.ui.state.ServerValidationUiState

class LoginViewModel(
    val navigator: Navigator,
    private val getInitialScreen: GetInitialScreen,
    private val importDatabase: ImportDatabase,
    private val validateServer: ValidateServer,
    private val appLinkNavigation: AppLinkNavigation,
    networkStatusProvider: NetworkStatusProvider,
) : ViewModel() {
    private val isNetworkOnline =
        networkStatusProvider.connectionStatus
            .stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                false,
            )

    private val _serverValidationState = MutableStateFlow(ServerValidationUiState())
    val serverValidationState = _serverValidationState.asStateFlow()

    private val _importDatabaseState = MutableStateFlow<DatabaseImportState?>(null)
    val importDatabaseState = _importDatabaseState.asStateFlow()

    private var serverValidationJob: Job? = null
    private val redirectUri = "https://vgarciabnz.github.io"
    
    // Auto-login credentials from app launcher deep link
    private var pendingAutoLoginUsername: String? = null
    private var pendingAutoLoginPassword: String? = null

    init {
        launchUseCase {
            appLinkNavigation.appLink.collect { urlString ->
                handleAppLink(urlString)
            }
        }
        goToInitialScreen()
    }

    private fun goToInitialScreen() {
        launchUseCase {
            val destination = getInitialScreen()
            navigator.navigate(
                destination = destination,
                navOptions = {
                    popUpTo(LoginScreenState.Loading) {
                        inclusive = true
                    }
                },
            )
        }
    }

    fun onValidateServer(serverUrl: String) {
        _serverValidationState.update {
            it.copy(
                currentServer = serverUrl,
                error = null,
                validationRunning = true,
            )
        }
        serverValidationJob =
            launchUseCase {
                val result =
                    withMinimumDuration { validateServer(serverUrl, isNetworkOnline.value) }
                when (result) {
                    is ServerValidationResult.Error -> {
                        _serverValidationState.update {
                            it.copy(
                                currentServer = serverUrl,
                                error = result.message,
                                validationRunning = false,
                            )
                        }
                    }

                    is ServerValidationResult.Legacy -> {
                        navigator.navigate(
                            destination =
                                LegacyLogin(
                                    serverName = result.serverName,
                                    allowRecovery = result.allowRecovery,
                                    selectedServer = serverUrl,
                                    selectedServerFlag = result.countryFlag,
                                    selectedUsername = null,
                                ),
                        )
                        stopValidation()
                    }

                    ServerValidationResult.Oauth -> {
                        navigator.navigate(OauthLogin(serverUrl))
                        stopValidation()
                    }
                }
            }
    }

    fun cancelServerValidation() {
        serverValidationJob?.cancel()
        stopValidation()
    }

    private fun stopValidation() {
        _serverValidationState.update { it.copy(validationRunning = false) }
    }

    private fun handleAppLink(urlString: String) {
        when {
            // Handle auto-login deep link from app launcher
            urlString.startsWith("dhis2://autologin") || urlString.startsWith("dhis2://login") -> {
                handleAutoLoginDeepLink(urlString)
            }
            // Handle OAuth redirect
            urlString.startsWith(redirectUri) -> {
                val code = urlString.substringAfter("code=").substringBefore('&')
                if (code.isNotEmpty()) {
                    // TODO "Use the authorization code to get a token and log in, then show statistics screen"
                } else {
                    val error = urlString.substringAfter("error=").substringBefore('&')
                    _serverValidationState.update {
                        it.copy(
                            error = error,
                            validationRunning = false,
                        )
                    }
                }
            }
        }
    }
    
    /**
     * Handles auto-login deep link from app launcher.
     * URL format: dhis2://autologin?server_url=<server>&username=<user>&password=<pass>
     * 
     * This will:
     * 1. Extract credentials from the URL
     * 2. Validate the server automatically
     * 3. Navigate to credentials screen with pre-filled username and password
     * 4. Auto-trigger login
     */
    private fun handleAutoLoginDeepLink(urlString: String) {
        // Parse query parameters from the URL
        val serverUrl = urlString.extractQueryParam("server_url") 
            ?: urlString.extractQueryParam("server")
        val username = urlString.extractQueryParam("username") 
            ?: urlString.extractQueryParam("user")
        val password = urlString.extractQueryParam("password") 
            ?: urlString.extractQueryParam("pass")
        
        if (serverUrl.isNullOrEmpty()) {
            return
        }
        
        // Store credentials for passing to credentials screen
        pendingAutoLoginUsername = username
        pendingAutoLoginPassword = password
        
        // Trigger server validation which will navigate to credentials screen
        onValidateServerForAutoLogin(serverUrl)
    }
    
    private fun String.extractQueryParam(param: String): String? {
        val regex = Regex("$param=([^&]*)")
        return regex.find(this)?.groupValues?.getOrNull(1)?.takeIf { it.isNotEmpty() }?.urlDecode()
    }
    
    /**
     * URL-decodes a string by replacing percent-encoded characters.
     * Handles common encodings for URLs, usernames, and passwords.
     */
    private fun String.urlDecode(): String {
        return this.replace("%21", "!")
            .replace("%22", "\"")
            .replace("%23", "#")
            .replace("%24", "$")
            .replace("%26", "&")
            .replace("%27", "'")
            .replace("%28", "(")
            .replace("%29", ")")
            .replace("%2A", "*")
            .replace("%2B", "+")
            .replace("%2C", ",")
            .replace("%2D", "-")
            .replace("%2E", ".")
            .replace("%2F", "/")
            .replace("%3A", ":")
            .replace("%3B", ";")
            .replace("%3C", "<")
            .replace("%3D", "=")
            .replace("%3E", ">")
            .replace("%3F", "?")
            .replace("%40", "@")
            .replace("%5B", "[")
            .replace("%5C", "\\")
            .replace("%5D", "]")
            .replace("%5E", "^")
            .replace("%5F", "_")
            .replace("%60", "`")
            .replace("%7B", "{")
            .replace("%7C", "|")
            .replace("%7D", "}")
            .replace("%7E", "~")
            .replace("%20", " ")
            .replace("%25", "%") // Must be last to avoid double-decoding
    }
    
    /**
     * Validates server for auto-login flow.
     * On success, navigates to credentials screen with username and password pre-filled.
     */
    private fun onValidateServerForAutoLogin(serverUrl: String) {
        _serverValidationState.update {
            it.copy(
                currentServer = serverUrl,
                error = null,
                validationRunning = true,
            )
        }
        serverValidationJob =
            launchUseCase {
                val result =
                    withMinimumDuration { validateServer(serverUrl, isNetworkOnline.value) }
                when (result) {
                    is ServerValidationResult.Error -> {
                        _serverValidationState.update {
                            it.copy(
                                currentServer = serverUrl,
                                error = result.message,
                                validationRunning = false,
                            )
                        }
                        // Clear pending credentials on error
                        pendingAutoLoginUsername = null
                        pendingAutoLoginPassword = null
                    }

                    is ServerValidationResult.Legacy -> {
                        navigator.navigate(
                            destination =
                                LegacyLogin(
                                    serverName = result.serverName,
                                    allowRecovery = result.allowRecovery,
                                    selectedServer = serverUrl,
                                    selectedServerFlag = result.countryFlag,
                                    selectedUsername = pendingAutoLoginUsername,
                                    autoLoginPassword = pendingAutoLoginPassword,
                                ),
                        )
                        stopValidation()
                        // Clear pending credentials after use
                        pendingAutoLoginUsername = null
                        pendingAutoLoginPassword = null
                    }

                    ServerValidationResult.Oauth -> {
                        navigator.navigate(OauthLogin(serverUrl))
                        stopValidation()
                        // Clear pending credentials - OAuth doesn't use username/password
                        pendingAutoLoginUsername = null
                        pendingAutoLoginPassword = null
                    }
                }
            }
    }

    fun onOauthLoginCancelled() {
        navigateUp()
    }

    fun onRecoveryCancelled() {
        navigateUp()
    }

    fun onBackToManageAccounts() {
        navigateUp()
    }

    private fun navigateUp() {
        launchUseCase {
            navigator.navigateUp()
        }
    }

    fun importDb(path: String) {
        launchUseCase {
            importDatabase(path)
                .fold(
                    onSuccess = {
                        _importDatabaseState.update {
                            DatabaseImportState.OnSuccess
                        }
                        goToInitialScreen()
                    },
                    onFailure = { error ->
                        _importDatabaseState.update {
                            error.message?.let {
                                DatabaseImportState.OnFailure(it)
                            }!!
                        }
                    },
                )
        }
    }
}

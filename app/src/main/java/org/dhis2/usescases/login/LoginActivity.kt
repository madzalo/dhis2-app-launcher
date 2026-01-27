package org.dhis2.usescases.login

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.graphics.toArgb
import org.dhis2.R
import org.dhis2.bindings.app
import org.dhis2.bindings.buildInfo
import org.dhis2.commons.Constants.SESSION_DIALOG_RQ
import org.dhis2.commons.dialogs.CustomDialog
import org.dhis2.commons.resources.ResourceManager
import org.dhis2.data.server.OpenIdSession
import org.dhis2.mobile.login.main.ui.navigation.AppLinkNavigation
import org.dhis2.mobile.login.main.ui.screen.LoginScreen
import org.dhis2.usescases.about.PolicyView
import org.dhis2.usescases.general.ActivityGlobalAbstract
import org.dhis2.usescases.main.MainActivity
import org.dhis2.usescases.sync.SyncActivity
import org.hisp.dhis.mobile.ui.designsystem.theme.DHIS2Theme
import org.hisp.dhis.mobile.ui.designsystem.theme.SurfaceColor
import org.koin.android.ext.android.inject
import timber.log.Timber
import javax.inject.Inject

const val EXTRA_SKIP_SYNC = "SKIP_SYNC"
const val FROM_MAIN_ACTIVITY = "FROM_MAIN_ACTIVITY"
const val EXTRA_SESSION_EXPIRED = "EXTRA_SESSION_EXPIRED"
const val EXTRA_ACCOUNT_DISABLED = "EXTRA_ACCOUNT_DISABLED"
const val IS_DELETION = "IS_DELETION"
const val ACCOUNTS_COUNT = "ACCOUNTS_COUNT"
const val FROM_SPLASH = "FROM_SPLASH"

class LoginActivity : ActivityGlobalAbstract() {
    override var handleEdgeToEdge = false

    @Inject
    lateinit var resourceManager: ResourceManager

    private val appLinkNavigation: AppLinkNavigation by inject()

    private var isPinScreenVisible = false

    private var skipSync = false
    private var fromHome = false

    companion object {
        fun bundle(
            skipSync: Boolean = false,
            accountsCount: Int = -1,
            isDeletion: Boolean = false,
            logOutReason: OpenIdSession.LogOutReason? = null,
            fromSplash: Boolean = false,
            fromMainActivity: Boolean = false,
        ): Bundle =
            Bundle().apply {
                putBoolean(EXTRA_SKIP_SYNC, skipSync)
                putBoolean(FROM_MAIN_ACTIVITY, fromMainActivity)
                putBoolean(IS_DELETION, isDeletion)
                putInt(ACCOUNTS_COUNT, accountsCount)
                putBoolean(FROM_SPLASH, fromSplash)
                when (logOutReason) {
                    OpenIdSession.LogOutReason.OPEN_ID -> putBoolean(EXTRA_SESSION_EXPIRED, true)
                    OpenIdSession.LogOutReason.DISABLED_ACCOUNT ->
                        putBoolean(
                            EXTRA_ACCOUNT_DISABLED,
                            true,
                        )

                    null -> {
                        // Nothing to do in this case
                    }
                }
            }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(SurfaceColor.Primary.toArgb()),
        )
        super.onCreate(savedInstanceState)

        checkMessage()

        skipSync = intent.getBooleanExtra(EXTRA_SKIP_SYNC, false)
        fromHome = intent.getBooleanExtra(FROM_MAIN_ACTIVITY, false)

        // Handle intent extras for auto-login on creation
        handleIntentExtras(intent)

        setContent {
            DHIS2Theme {
                LoginScreen(
                    versionName = buildInfo(),
                    fromHome = fromHome,
                    onNavigateToHome = {
                        app().createUserComponent()
                        startActivity(MainActivity::class.java, null, true, true, null)
                    },
                    onNavigateToSync = {
                        app().createUserComponent()
                        startActivity(SyncActivity::class.java, null, true, true, null)
                    },
                    onNavigateToPrivacyPolicy = {
                        activity?.let {
                            startActivity(Intent(it, PolicyView::class.java))
                        }
                    },
                    onFinish = {
                        finish()
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Handle intent extras when receiving new intent
        handleIntentExtras(intent)
    }

    override fun onResume() {
        super.onResume()
        val appLinkAction = intent?.action
        val appLinkData: Uri? = intent?.data
        if (Intent.ACTION_VIEW == appLinkAction && appLinkData != null) {
            appLinkNavigation.appLink.tryEmit(appLinkData.toString())
            intent?.action = null
        }
    }

    // ===============================================
    // Intent Handling for Auto-Login from App Launcher
    // ===============================================
    private fun handleIntentExtras(intent: Intent?) {
        if (intent == null) return

        // Check for intent extras (from ADB command or app launcher)
        val serverUrl = intent.getStringExtra("server_url") ?: intent.getStringExtra("server")
        val username = intent.getStringExtra("username") ?: intent.getStringExtra("user")
        val password = intent.getStringExtra("password") ?: intent.getStringExtra("pass")

        // Check for deep link parameters (from dhis2:// URL)
        intent.data?.let { uri ->
            if (uri.scheme == "dhis2" && uri.host == "login") {
                val deepLinkServer = uri.getQueryParameter("server_url") ?: uri.getQueryParameter("server")
                val deepLinkUsername = uri.getQueryParameter("username") ?: uri.getQueryParameter("user")
                val deepLinkPassword = uri.getQueryParameter("password") ?: uri.getQueryParameter("pass")

                // Deep link parameters take precedence
                triggerAutoLogin(
                    deepLinkServer ?: serverUrl,
                    deepLinkUsername ?: username,
                    deepLinkPassword ?: password
                )
                return
            }
        }

        // Use intent extras if no deep link
        if (serverUrl != null || username != null || password != null) {
            triggerAutoLogin(serverUrl, username, password)
        }
    }

    /**
     * Triggers auto-login by emitting a specially formatted URL to AppLinkNavigation.
     * The new Compose-based login flow uses AppLinkNavigation to handle deep links.
     * 
     * We construct a URL with the format:
     * dhis2://login?server_url=<server>&username=<user>&password=<pass>
     * 
     * This will be processed by the login module's ViewModel to:
     * 1. Auto-fill the server URL and validate it
     * 2. Navigate to credentials screen with pre-filled username
     * 3. Auto-fill password and trigger login
     */
    private fun triggerAutoLogin(serverUrl: String?, username: String?, password: String?) {
        if (serverUrl.isNullOrEmpty()) {
            Timber.d("Auto-login: No server URL provided")
            return
        }

        try {
            // Build the auto-login deep link URL
            val builder = Uri.Builder()
                .scheme("dhis2")
                .authority("autologin")
                .appendQueryParameter("server_url", serverUrl)
            
            if (!username.isNullOrEmpty()) {
                builder.appendQueryParameter("username", username)
            }
            if (!password.isNullOrEmpty()) {
                builder.appendQueryParameter("password", password)
            }

            val autoLoginUrl = builder.build().toString()
            Timber.d("Auto-login: Emitting URL to AppLinkNavigation: $autoLoginUrl")
            
            // Emit the URL to AppLinkNavigation for processing by the login ViewModel
            appLinkNavigation.appLink.tryEmit(autoLoginUrl)
            
        } catch (e: Exception) {
            Timber.e(e, "Auto-login: Failed to construct auto-login URL")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (isPinScreenVisible) {
            isPinScreenVisible = false
        } else {
            super.onBackPressed()
            finish()
        }
    }

    private fun checkMessage() {
        if (intent.getBooleanExtra(EXTRA_SESSION_EXPIRED, false)) {
            showSessionExpired()
        } else if (intent.getBooleanExtra(EXTRA_ACCOUNT_DISABLED, false)) {
            showAccountDisabled()
        }
    }

    private fun showSessionExpired() {
        val sessionDialog =
            CustomDialog(
                this,
                getString(R.string.openid_session_expired),
                getString(R.string.openid_session_expired_message),
                getString(R.string.action_accept),
                null,
                SESSION_DIALOG_RQ,
                null,
            )
        sessionDialog.setCancelable(false)
        sessionDialog.show()
    }

    private fun showAccountDisabled() {
        val sessionDialog =
            CustomDialog(
                this,
                getString(R.string.account_disable_title),
                getString(R.string.account_disable_message),
                getString(R.string.action_accept),
                null,
                SESSION_DIALOG_RQ,
                null,
            )
        sessionDialog.setCancelable(false)
        sessionDialog.show()
    }
}

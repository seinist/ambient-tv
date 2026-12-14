package com.ambient.tv.ui.settings

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.SettingsActionRow
import com.ambient.tv.ui.common.StatusLine
import com.ambient.tv.ui.common.StatusTone
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.x.XAccountStore
import com.ambient.tv.x.XClient
import com.ambient.tv.x.XLoginActivity
import com.ambient.tv.x.XRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class XAccountViewModel @Inject constructor(
    accounts: XAccountStore,
    private val client: XClient,
    private val repository: XRepository,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
) : ViewModel() {
    private var qrServer: com.ambient.tv.x.XQrLoginServer? = null
    private val mutableQrUrl = MutableStateFlow<String?>(null)
    /** The QR code's link while the TV waits for the phone; null when none is open. */
    val qrUrl = mutableQrUrl.asStateFlow()
    private val mutableQrUnavailable = MutableStateFlow(false)
    val qrUnavailable = mutableQrUnavailable.asStateFlow()

    /** Opens the LAN endpoint the phone app sends the sealed session to (10 minutes). */
    fun startQr() {
        stopQr()
        mutableFailed.value = false
        val server = com.ambient.tv.x.XQrLoginServer.start(context, QR_LIFETIME_MS) { auth, csrf, userId ->
            val ok = kotlinx.coroutines.runBlocking { client.sessionFromAuthToken(auth, csrf, userId).isSuccess }
            if (!ok) mutableFailed.value = true else viewModelScope.launch { stopQr() }
            ok
        }
        qrServer = server
        mutableQrUnavailable.value = server == null
        mutableQrUrl.value = server?.url
    }

    fun stopQr() {
        qrServer?.close()
        qrServer = null
        mutableQrUrl.value = null
    }

    override fun onCleared() { stopQr(); super.onCleared() }
    val session = accounts.session
    private val mutableBusy = MutableStateFlow(false)
    val busy = mutableBusy.asStateFlow()
    private val mutableFailed = MutableStateFlow(false)
    val failed = mutableFailed.asStateFlow()

    /** Signs in with an `auth_token` copied from a browser; X confirms the account before it is kept. */
    fun useToken(token: String) {
        val value = token.trim().removePrefix("auth_token=").trim()
        if (value.isEmpty() || mutableBusy.value) return
        mutableBusy.value = true
        mutableFailed.value = false
        viewModelScope.launch {
            mutableFailed.value = client.sessionFromAuthToken(value, null, null).isFailure
            mutableBusy.value = false
        }
    }

    fun signInFinished(success: Boolean) { mutableFailed.value = !success && session.value == null }

    private companion object { const val QR_LIFETIME_MS = 10 * 60 * 1000L }

    fun signOut() {
        repository.signOut()
        XLoginActivity.clearCookies()
        mutableFailed.value = false
    }
}

/** The X account card: notice, sign-in status and the two ways to sign in. */
@Composable
@Suppress("DEPRECATION") // Value-based password masking with the existing TvTextField API.
internal fun XAccountSettings(viewModel: XAccountViewModel = hiltViewModel()) {
    val session by viewModel.session.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val failed by viewModel.failed.collectAsState()
    val qrUrl by viewModel.qrUrl.collectAsState()
    val qrUnavailable by viewModel.qrUnavailable.collectAsState()
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    var token by remember { mutableStateOf("") }
    val context = LocalContext.current
    val login = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        viewModel.signInFinished(result.resultCode == android.app.Activity.RESULT_OK)
    }
    SettingsGroup(title = stringResource(R.string.x_account), card = true) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Shown before any sign-in step: what this client is and what it risks.
            Text(stringResource(R.string.x_unofficial_notice), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface)
            val current = session
            if (current != null) {
                val who = listOfNotNull(current.name, current.screenName?.let { "@$it" }).joinToString(" · ").ifBlank { "X" }
                StatusLine(stringResource(R.string.x_signed_in_as, who), StatusTone.OK)
                SettingsActionRow {
                    TvActionButton(text = stringResource(R.string.action_sign_out), onClick = viewModel::signOut)
                }
            } else {
                Text(stringResource(R.string.x_signed_out), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.x_sign_in_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                SettingsActionRow {
                    // TV: the phone signs in (its browser and keyboard), like Spotify's and Monogram's QR sign-in.
                    if (!handheld) TvActionButton(
                        text = stringResource(R.string.x_qr_sign_in),
                        onClick = viewModel::startQr,
                        enabled = !busy,
                    )
                    TvActionButton(
                        text = stringResource(if (handheld) R.string.action_sign_in else R.string.x_sign_in_on_device),
                        onClick = { login.launch(Intent(context, XLoginActivity::class.java)) },
                        enabled = !busy,
                    )
                }
                if (qrUnavailable) StatusLine(stringResource(R.string.x_qr_no_network), StatusTone.WARNING)
                Text(stringResource(R.string.x_token_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.x_token_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                TvTextField(
                    value = token,
                    onValueChange = { token = it.filterNot(Char::isWhitespace).take(200) },
                    label = stringResource(R.string.x_token_title),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
                SettingsActionRow {
                    TvActionButton(
                        text = stringResource(R.string.x_token_save),
                        onClick = { viewModel.useToken(token); token = "" },
                        enabled = token.isNotBlank() && !busy,
                        loading = busy,
                    )
                }
            }
            if (failed) StatusLine(stringResource(R.string.x_sign_in_failed), StatusTone.ERROR)
        }
    }
    val qr = qrUrl
    if (qr != null && session == null) {
        com.ambient.tv.ui.common.QrCodeDialog(
            title = stringResource(R.string.x_qr_title),
            hint = stringResource(R.string.x_qr_steps),
            payload = qr,
            onDismiss = viewModel::stopQr,
            footer = { TvActionButton(text = stringResource(R.string.action_close), onClick = viewModel::stopQr) },
        )
    }
}

package com.ambient.tv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.R
import com.ambient.tv.data.telegram.MonogramLoginStep
import com.ambient.tv.data.telegram.TelegramRepository
import com.ambient.tv.ui.common.QrCodeDialog
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.SettingsActionRow
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.ui.common.openLoginLink
import com.ambient.tv.ui.mobile.LocalHandheldUi
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

@HiltViewModel
class MonogramAccountViewModel @Inject constructor(
    val repository: TelegramRepository,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
) : ViewModel() {
    val login = repository.login
    private val mutableCredentialsRevision = MutableStateFlow(0)
    val credentialsRevision = mutableCredentialsRevision.asStateFlow()
    private val mutableCredentialsError = MutableStateFlow<String?>(null)
    val credentialsError = mutableCredentialsError.asStateFlow()
    private val mutableSavingCredentials = MutableStateFlow(false)
    val savingCredentials = mutableSavingCredentials.asStateFlow()

    fun saveApiCredentials(id: String, hash: String) {
        if (mutableSavingCredentials.value) return
        mutableSavingCredentials.value = true
        mutableCredentialsError.value = null
        viewModelScope.launch {
            try {
                repository.configureApiCredentials(id, hash)
                mutableCredentialsRevision.value++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Validation errors contain no secrets. Never include user-supplied values.
                mutableCredentialsError.value = when (failure) {
                    is IllegalArgumentException -> context.getString(R.string.monogram_error_api_credentials)
                    else -> context.getString(R.string.monogram_error_signout_first)
                }
            } finally {
                mutableSavingCredentials.value = false
            }
        }
    }
    fun initialize() { viewModelScope.launch { repository.restoreIfNeeded() } }
    private var pollJob: Job? = null
    fun qr() {
        viewModelScope.launch { repository.requestQr(); watchQr() }
    }
    private fun watchQr() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (repository.login.value.step == MonogramLoginStep.QR) {
                delay(1_800)
                if (repository.login.value.step == MonogramLoginStep.QR) repository.pollQr()
            }
        }
    }
    fun phone(phone: String) { viewModelScope.launch { repository.requestPhone(phone) } }
    fun code(code: String) { viewModelScope.launch { repository.confirmCode(code) } }
    fun resend() { viewModelScope.launch { repository.resendCode() } }
    fun password(password: String) { viewModelScope.launch { repository.confirmPassword(password) } }
    fun logout() { pollJob?.cancel(); viewModelScope.launch { repository.signOut() } }
    override fun onCleared() { pollJob?.cancel(); super.onCleared() }
}

@Composable
// Keep value-based password masking while the field uses the existing editing API.
@Suppress("DEPRECATION")
internal fun MonogramAccountSettings(
    allowSignIn: Boolean = true,
    viewModel: MonogramAccountViewModel = hiltViewModel(),
) {
    val login by viewModel.login.collectAsState()
    val revision by viewModel.credentialsRevision.collectAsState()
    val saveError by viewModel.credentialsError.collectAsState()
    val saving by viewModel.savingCredentials.collectAsState()
    var apiId by remember(viewModel) { mutableStateOf(viewModel.repository.configuredApiId) }
    var apiHash by remember(viewModel) { mutableStateOf(viewModel.repository.configuredApiHash) }
    val configured = remember(revision) { viewModel.repository.apiCredentialsReady }
    val canEditCredentials = login.step in setOf(
        MonogramLoginStep.READY, MonogramLoginStep.UNAVAILABLE) && !login.busy && !saving
    val validId = apiId.toIntOrNull()?.let { it > 0 } == true
    val validHash = apiHash.matches(Regex("[A-Fa-f0-9]{32}"))
    LaunchedEffect(allowSignIn) { if (allowSignIn) viewModel.initialize() }
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var qrDismissed by remember(login.qrUrl) { mutableStateOf(false) }
    var showApiDashboardQr by remember { mutableStateOf(false) }
    var apiDashboardError by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val handheld = LocalHandheldUi.current
    LaunchedEffect(login.step) {
        if (login.step == MonogramLoginStep.AUTHORIZED) { code = ""; password = "" }
    }
    // Identical account-setup hierarchy to Spotify: one card for application identity,
    // live sign-in status, and context-appropriate actions. No Telegram session is saved here.
    SettingsGroup(title = stringResource(R.string.telegram_account), card = true) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Shown before any API key or sign-in step: this is not Telegram's own app.
            Text(stringResource(R.string.monogram_unofficial_notice),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface)
            val builtIn = com.ambient.tv.data.local.BuiltInKeys.monogram != null
            if (!builtIn) {
            Text(stringResource(R.string.monogram_api_settings),
                style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.monogram_api_setup_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)

            // TvTextField has no disabled mode. For active accounts use read-only labels
            // and a masked hash; modifying an existing native session requires sign-out.
            if (login.step in setOf(MonogramLoginStep.READY, MonogramLoginStep.UNAVAILABLE)) {
                TvTextField(
                    value = apiId,
                    onValueChange = { apiId = it.filter(Char::isDigit).take(10) },
                    label = stringResource(R.string.monogram_api_id),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                TvTextField(
                    value = apiHash,
                    onValueChange = { apiHash = it.trim().take(32) },
                    label = stringResource(R.string.monogram_api_hash),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text(stringResource(R.string.monogram_api_id) + ": " +
                    viewModel.repository.configuredApiId.ifBlank { "—" },
                    style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.monogram_api_hash) + ": " +
                    (if (configured) "••••••••" else "—"),
                    style = MaterialTheme.typography.bodyMedium)
            }

            Text(
                stringResource(if (configured) R.string.monogram_api_ready
                    else R.string.monogram_api_required),
                style = MaterialTheme.typography.bodySmall,
                color = if (configured) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (login.step == MonogramLoginStep.AUTHORIZED) {
                Text(stringResource(R.string.monogram_api_sign_out_first),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            saveError?.let { com.ambient.tv.ui.common.StatusLine(it, com.ambient.tv.ui.common.StatusTone.ERROR) }

            SettingsActionRow {
                TvActionButton(
                    text = stringResource(R.string.monogram_api_save),
                    onClick = { viewModel.saveApiCredentials(apiId, apiHash) },
                    enabled = canEditCredentials && validId && validHash &&
                        (apiId != viewModel.repository.configuredApiId ||
                            !apiHash.equals(viewModel.repository.configuredApiHash, ignoreCase = true)),
                    loading = saving,
                )
                TvActionButton(
                    text = stringResource(R.string.monogram_api_open_dashboard),
                    onClick = {
                        if (handheld) {
                            apiDashboardError = !openLoginLink(context, "https://my.telegram.org/apps")
                        } else showApiDashboardQr = true
                    },
                )
            }
            if (apiDashboardError) com.ambient.tv.ui.common.StatusLine(stringResource(R.string.monogram_api_open_failed), com.ambient.tv.ui.common.StatusTone.ERROR)
            }

            val status = when {
                login.busy || saving -> stringResource(R.string.monogram_login_busy)
                login.step == MonogramLoginStep.AUTHORIZED ->
                    stringResource(R.string.monogram_connected, login.account ?: "Monogram")
                login.step == MonogramLoginStep.UNAVAILABLE ->
                    stringResource(R.string.settings_telegram_native_missing)
                login.step == MonogramLoginStep.QR -> stringResource(R.string.monogram_qr_pending)
                login.step == MonogramLoginStep.CODE -> stringResource(R.string.monogram_login_check_code)
                login.step == MonogramLoginStep.PASSWORD -> stringResource(R.string.monogram_login_check_password)
                else -> stringResource(R.string.monogram_login_signed_out)
            }
            Text(status, color = if (login.step == MonogramLoginStep.AUTHORIZED)
                MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)

            if (!allowSignIn) {
                Text(stringResource(R.string.monogram_login_enable_source),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else when (login.step) {
                MonogramLoginStep.UNAVAILABLE -> Unit
                MonogramLoginStep.AUTHORIZED -> {
                    SettingsActionRow {
                        TvActionButton(text = stringResource(R.string.action_sign_out),
                            onClick = viewModel::logout, enabled = !login.busy, loading = login.busy)
                    }
                }
                else -> {
                    if (configured) {
                        // On TV, the QR is the primary button. Reopen an existing token
                        // without requesting a new one (which would invalidate the old QR).
                        if (!handheld) {
                            SettingsActionRow {
                                TvActionButton(
                                    text = stringResource(R.string.monogram_sign_in_qr),
                                    onClick = {
                                        if (login.step == MonogramLoginStep.QR && !login.qrUrl.isNullOrBlank())
                                            qrDismissed = false
                                        else viewModel.qr()
                                    },
                                    enabled = !login.busy, loading = login.busy,
                                )
                            }
                        }
                        // The phone route also works when a TV QR is already pending.
                        if (login.step !in setOf(MonogramLoginStep.PASSWORD, MonogramLoginStep.CODE)) {
                            Text(stringResource(R.string.monogram_login_phone_alternative),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TvTextField(
                                value = phone,
                                onValueChange = { phone = it },
                                label = stringResource(R.string.monogram_phone),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            SettingsActionRow {
                                TvActionButton(
                                    text = stringResource(R.string.monogram_sign_in_phone),
                                    onClick = { viewModel.phone(phone.trim()) },
                                    enabled = !login.busy && phone.trim().startsWith("+") &&
                                        phone.trim().length in 7..19,
                                    loading = login.busy,
                                )
                            }
                        }
                        if (login.step == MonogramLoginStep.CODE) {
                            TvTextField(value = code, onValueChange = { code = it },
                                label = stringResource(R.string.monogram_code),
                                modifier = Modifier.fillMaxWidth())
                            SettingsActionRow {
                                TvActionButton(text = stringResource(R.string.monogram_verify_code),
                                    enabled = !login.busy && code.isNotBlank(),
                                    loading = login.busy, onClick = { viewModel.code(code.trim()) })
                                TvActionButton(text = stringResource(R.string.monogram_resend_code),
                                    enabled = !login.busy, onClick = viewModel::resend)
                            }
                        }
                        if (login.step == MonogramLoginStep.PASSWORD) {
                            TvTextField(value = password, onValueChange = { password = it },
                                label = stringResource(R.string.monogram_password),
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth())
                            SettingsActionRow {
                                TvActionButton(text = stringResource(R.string.monogram_verify_password),
                                    enabled = !login.busy && password.isNotBlank(),
                                    loading = login.busy, onClick = { viewModel.password(password) })
                            }
                        }
                    }
                    login.error?.let { com.ambient.tv.ui.common.StatusLine(it, com.ambient.tv.ui.common.StatusTone.ERROR) }
                }
            }
        }
    }
    if (showApiDashboardQr) {
        QrCodeDialog(
            title = stringResource(R.string.monogram_api_open_dashboard),
            hint = stringResource(R.string.monogram_api_setup_hint),
            payload = "https://my.telegram.org/apps",
            onDismiss = { showApiDashboardQr = false },
            footer = {
                TvActionButton(text = stringResource(R.string.action_close),
                    onClick = { showApiDashboardQr = false })
            },
        )
    }
    val qr = login.qrUrl
    if (login.step == MonogramLoginStep.QR && !qr.isNullOrBlank() && !qrDismissed) {
        QrCodeDialog(
            title = stringResource(R.string.monogram_sign_in_qr),
            hint = stringResource(R.string.monogram_qr_hint),
            payload = qr,
            onDismiss = { qrDismissed = true },
            footer = {
                TvActionButton(text = stringResource(R.string.action_close),
                    onClick = { qrDismissed = true })
            },
        )
    }
}

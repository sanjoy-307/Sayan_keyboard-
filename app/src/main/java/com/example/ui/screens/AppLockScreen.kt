package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.security.AppLockManager
import kotlinx.coroutines.delay

@Composable
fun AppLockScreen(
    errorMessage: String?,
    lockoutUntilMs: Long,
    biometricAvailable: Boolean,
    biometricEnabled: Boolean,
    onUnlockWithPin: (String) -> Unit,
    onRequestBiometric: () -> Unit,
    modifier: Modifier = Modifier,
    lockoutUntilElapsedMs: Long = 0L,
    lockoutBootCount: Int = -1
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val bootCount = remember(context) { AppLockManager.currentBootCount(context) }
    var pinInput by remember { mutableStateOf("") }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var nowElapsedMs by remember { mutableLongStateOf(AppLockManager.currentElapsedMsOrZero()) }
    val lockedOut = AppLockManager.isLockedOut(
        lockoutUntilMs = lockoutUntilMs,
        nowMs = nowMs,
        lockoutUntilElapsedMs = lockoutUntilElapsedMs,
        lockoutBootCount = lockoutBootCount,
        currentElapsedMs = nowElapsedMs,
        currentBootCount = bootCount
    )
    val remainingSec = AppLockManager.remainingLockoutSeconds(
        lockoutUntilMs = lockoutUntilMs,
        nowMs = nowMs,
        lockoutUntilElapsedMs = lockoutUntilElapsedMs,
        lockoutBootCount = lockoutBootCount,
        currentElapsedMs = nowElapsedMs,
        currentBootCount = bootCount
    )

    LaunchedEffect(lockoutUntilMs, lockoutUntilElapsedMs, lockoutBootCount) {
        nowMs = System.currentTimeMillis()
        nowElapsedMs = AppLockManager.currentElapsedMsOrZero()
        while (AppLockManager.isLockedOut(
                lockoutUntilMs = lockoutUntilMs,
                nowMs = nowMs,
                lockoutUntilElapsedMs = lockoutUntilElapsedMs,
                lockoutBootCount = lockoutBootCount,
                currentElapsedMs = nowElapsedMs,
                currentBootCount = bootCount
            )
        ) {
            delay(500L)
            nowMs = System.currentTimeMillis()
            nowElapsedMs = AppLockManager.currentElapsedMsOrZero()
        }
    }

    LaunchedEffect(biometricAvailable, biometricEnabled, lockoutUntilMs, lockoutUntilElapsedMs, lockoutBootCount) {
        val currentlyLockedOut = AppLockManager.isLockedOut(
            lockoutUntilMs = lockoutUntilMs,
            nowMs = System.currentTimeMillis(),
            lockoutUntilElapsedMs = lockoutUntilElapsedMs,
            lockoutBootCount = lockoutBootCount,
            currentElapsedMs = AppLockManager.currentElapsedMsOrZero(),
            currentBootCount = bootCount
        )
        if (biometricEnabled && biometricAvailable && !currentlyLockedOut) {
            onRequestBiometric()
        }
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.size(64.dp)
                    ) {
                        Column(
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = stringResource(R.string.app_lock_title),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.app_lock_title),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = stringResource(R.string.app_lock_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )

                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { raw ->
                            pinInput = raw.filter { it in '0'..'9' }.take(AppLockManager.MAX_PIN_LENGTH)
                        },
                        label = { Text(stringResource(R.string.app_lock_pin_label)) },
                        singleLine = true,
                        enabled = !lockedOut,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (!lockedOut && pinInput.isNotEmpty()) {
                                    onUnlockWithPin(pinInput)
                                    pinInput = ""
                                }
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("app_lock_pin_input")
                    )

                    if (lockedOut) {
                        Text(
                            text = "Too many failed attempts. Try again in ${remainingSec}s.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.testTag("app_lock_lockout_text")
                        )
                    } else if (!errorMessage.isNullOrBlank()) {
                        Text(
                            text = errorMessage,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.testTag("app_lock_error_text")
                        )
                    }

                    Button(
                        onClick = {
                            onUnlockWithPin(pinInput)
                            pinInput = ""
                        },
                        enabled = !lockedOut && pinInput.length >= AppLockManager.MIN_PIN_LENGTH,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("app_lock_unlock_btn")
                    ) {
                        Text(stringResource(R.string.app_lock_unlock))
                    }

                    if (biometricEnabled && biometricAvailable) {
                        OutlinedButton(
                            onClick = onRequestBiometric,
                            enabled = !lockedOut,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("app_lock_biometric_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Fingerprint,
                                contentDescription = stringResource(R.string.app_lock_use_biometric),
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.app_lock_use_biometric))
                        }
                    }
                }
            }
        }
    }
}

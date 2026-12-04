package com.reelkit.app.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat

fun hasLegacyWriteStoragePermission(context: Context): Boolean =
    Build.VERSION.SDK_INT >= 29 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

/**
 * Returns a save-action runner that checks/requests legacy WRITE_EXTERNAL_STORAGE on Android 8/9 (API 26–28)
 * before invoking [action]; on API >= 29 (scoped storage) runs [action] immediately.
 */
@Composable
fun rememberMediaSavePermissionGate(
    context: Context,
    onDenied: () -> Unit,
): (() -> Unit) -> Unit {
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pendingAction
        pendingAction = null
        if (granted) {
            action?.invoke()
        } else {
            onDenied()
        }
    }
    return remember(context, onDenied) {
        { action ->
            if (hasLegacyWriteStoragePermission(context)) {
                action()
            } else {
                pendingAction = action
                launcher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
    }
}

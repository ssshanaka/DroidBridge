package com.example.installer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.example.DroidBridgeApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class InstallStatusReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val packageName = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME) ?: "unknown"
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
        val deploymentId = intent.getLongExtra(EXTRA_DEPLOYMENT_ID, -1L)
        val autoLaunch = intent.getBooleanExtra(EXTRA_AUTO_LAUNCH, false)

        val app = context.applicationContext as? DroidBridgeApp ?: return

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirmIntent) }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                CoroutineScope(Dispatchers.IO).launch {
                    app.coordinator.onInstallCompleted(
                        deploymentId = deploymentId,
                        packageName = packageName,
                        success = true,
                        message = "Installed successfully",
                        autoLaunch = autoLaunch
                    )
                }
            }
            else -> {
                val errorMsg = message.ifBlank { "Install failed (status $status)" }
                CoroutineScope(Dispatchers.IO).launch {
                    app.coordinator.onInstallCompleted(
                        deploymentId = deploymentId,
                        packageName = packageName,
                        success = false,
                        message = errorMsg,
                        autoLaunch = false
                    )
                }
            }
        }
    }

    companion object {
        const val EXTRA_DEPLOYMENT_ID = "extra_deployment_id"
        const val EXTRA_AUTO_LAUNCH = "extra_auto_launch"
    }
}

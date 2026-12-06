package com.example.installer

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import com.example.protocol.PendingApkInstall
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class ApkInstallerManager(private val context: Context) {

    private val iconCache = ConcurrentHashMap<String, Bitmap>()

    fun getCachedAppIcon(transferId: String): Bitmap? = iconCache[transferId]

    fun inspectApkBundle(
        transferId: String,
        apkFiles: List<File>,
        packageNameHint: String?,
        autoLaunch: Boolean,
        sourceIde: String
    ): PendingApkInstall? {
        val baseApk = apkFiles.firstOrNull { it.exists() && it.length() > 0 } ?: return null
        val pm = context.packageManager
        val flags = PackageManager.GET_PERMISSIONS
        @Suppress("DEPRECATION")
        val pkgInfo = pm.getPackageArchiveInfo(baseApk.absolutePath, flags)

        val appInfo = pkgInfo?.applicationInfo?.apply {
            sourceDir = baseApk.absolutePath
            publicSourceDir = baseApk.absolutePath
        }

        val resolvedPkg = pkgInfo?.packageName ?: packageNameHint ?: "unknown.package"
        val resolvedName = appInfo?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
            ?: resolvedPkg.substringAfterLast('.')
        val versionName = pkgInfo?.versionName ?: "1.0"
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo?.longVersionCode ?: 1L
        } else {
            @Suppress("DEPRECATION")
            (pkgInfo?.versionCode ?: 1).toLong()
        }

        val permissions = pkgInfo?.requestedPermissions?.toList() ?: emptyList()
        val totalSize = apkFiles.sumOf { it.length() }

        val isUpdate = runCatching {
            pm.getPackageInfo(resolvedPkg, 0)
            true
        }.getOrDefault(false)

        appInfo?.let { info ->
            runCatching { pm.getApplicationIcon(info) }.getOrNull()?.let { drawable ->
                iconCache[transferId] = drawableToBitmap(drawable)
            }
        }

        return PendingApkInstall(
            transferId = transferId,
            packageName = resolvedPkg,
            appName = resolvedName,
            versionName = versionName,
            versionCode = versionCode,
            totalSizeBytes = totalSize,
            apkPaths = apkFiles.map { it.absolutePath },
            requestedPermissions = permissions,
            isUpdate = isUpdate,
            autoLaunchRequested = autoLaunch,
            sourceIde = sourceIde
        )
    }

    fun importApkFromUri(uri: Uri): List<File>? {
        val transferId = UUID.randomUUID().toString()
        val dir = File(context.cacheDir, "apks/$transferId").apply { mkdirs() }
        val outFile = File(dir, "local_base.apk")
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output)
                }
            }
            if (outFile.exists() && outFile.length() > 0) listOf(outFile) else null
        }.getOrNull()
    }

    fun commitInstallSession(
        pending: PendingApkInstall,
        deploymentId: Long,
        autoLaunch: Boolean
    ): Result<Unit> {
        return runCatching {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(pending.packageName)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                }
            }

            val sessionId = installer.createSession(params)
            val session = installer.openSession(sessionId)
            try {
                pending.apkPaths.forEachIndexed { index, path ->
                    val file = File(path)
                    if (!file.exists()) return@forEachIndexed
                    session.openWrite("split_$index.apk", 0, file.length()).use { out ->
                        FileInputStream(file).use { input ->
                            input.copyTo(out)
                        }
                        session.fsync(out)
                    }
                }

                val callbackIntent = Intent(context, InstallStatusReceiver::class.java).apply {
                    putExtra(InstallStatusReceiver.EXTRA_DEPLOYMENT_ID, deploymentId)
                    putExtra(InstallStatusReceiver.EXTRA_AUTO_LAUNCH, autoLaunch)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0

                val pendingIntent = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    callbackIntent,
                    flags
                )
                session.commit(pendingIntent.intentSender)
            } finally {
                session.close()
            }
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        return context.packageManager.canRequestPackageInstalls()
    }

    private fun drawableToBitmap(drawable: Drawable): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return drawable.bitmap
        }
        val width = drawable.intrinsicWidth.coerceAtLeast(96)
        val height = drawable.intrinsicHeight.coerceAtLeast(96)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }
}

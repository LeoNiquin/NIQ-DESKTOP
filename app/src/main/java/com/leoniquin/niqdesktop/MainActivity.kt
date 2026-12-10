package com.leoniquin.niqdesktop

import android.app.Activity
import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.role.RoleManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricPrompt
import android.hardware.biometrics.BiometricManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executor

class MainActivity : Activity() {
    private lateinit var web: WebView
    private val fileRequest = 4101
    private val folderRequest = 4102
    private val credentialRequest = 4103
    private val adminRequest = 4104
    private val homeRoleRequest = 4105
    private val adminComponent by lazy { ComponentName(this, NiqDeviceAdminReceiver::class.java) }
    private val executor: Executor by lazy { Executor { command -> runOnUiThread(command) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = true
        web.webViewClient = WebViewClient()
        web.webChromeClient = WebChromeClient()
        web.addJavascriptInterface(DesktopBridge(), "NIQ")
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")
    }

    inner class DesktopBridge {
        @JavascriptInterface fun getApps(): String {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
            val result = JSONArray()
            pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
                .sortedBy { it.loadLabel(pm).toString().lowercase() }
                .forEach { result.put(JSONObject().put("name", it.loadLabel(pm).toString()).put("packageName", it.activityInfo.packageName)) }
            return result.toString()
        }
        @JavascriptInterface fun launchApp(packageName: String) {
            runOnUiThread { packageManager.getLaunchIntentForPackage(packageName)?.let { startActivity(it) } }
        }
        @JavascriptInterface fun deviceInfo(): String {
            val memory = ActivityManager.MemoryInfo()
            (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(memory)
            val stat = StatFs(Environment.getDataDirectory().path)
            return JSONObject().put("model", Build.MODEL).put("android", Build.VERSION.RELEASE)
                .put("ram", String.format(java.util.Locale.US, "%.1f GB libres", memory.availMem / 1073741824.0))
                .put("storage", String.format(java.util.Locale.US, "%.1f GB libres", stat.availableBytes / 1073741824.0)).toString()
        }
        @JavascriptInterface fun pickFiles() {
            runOnUiThread {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }
                startActivityForResult(intent, fileRequest)
            }
        }
        @JavascriptInterface fun pickFolder() { runOnUiThread { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), folderRequest) } }
        @JavascriptInterface fun openSettings(kind: String) {
            runOnUiThread {
                val action = when (kind) {
                    "wifi" -> Settings.ACTION_WIFI_SETTINGS
                    "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                    "display" -> Settings.ACTION_DISPLAY_SETTINGS
                    "sound" -> Settings.ACTION_SOUND_SETTINGS
                    else -> Settings.ACTION_SETTINGS
                }
                runCatching { startActivity(Intent(action)) }.onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }
        }
        @JavascriptInterface fun authenticate() { runOnUiThread { authenticateWithDeviceLock() } }
        @JavascriptInterface fun lockScreen() { runOnUiThread { lockDeviceNow() } }
        @JavascriptInterface fun requestLockAdmin() { runOnUiThread { requestDeviceAdmin() } }
        @JavascriptInterface fun lockAdminEnabled(): Boolean =
            (getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager).isAdminActive(adminComponent)
        @JavascriptInterface fun hasDeviceCredential(): Boolean =
            (getSystemService(KEYGUARD_SERVICE) as KeyguardManager).isDeviceSecure
        @JavascriptInterface fun isDefaultLauncher(): Boolean = isHomeRoleHeld()
        @JavascriptInterface fun requestDefaultLauncher() { runOnUiThread { requestHomeRole() } }
    }

    private fun authenticateWithDeviceLock() {
        val keyguard = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        if (!keyguard.isDeviceSecure) {
            authResult(false, "Configura primero huella, patrón, PIN o contraseña en Android.")
            return
        }
        if (Build.VERSION.SDK_INT >= 30) {
            val prompt = BiometricPrompt.Builder(this)
                .setTitle("Desbloquear NIQ DESKTOP")
                .setSubtitle("Usa el método de seguridad configurado en tu teléfono")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                .build()
            prompt.authenticate(CancellationSignal(), executor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = authResult(true, "Identidad confirmada por Android")
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = authResult(false, errString.toString())
                override fun onAuthenticationFailed() { web.post { web.evaluateJavascript("window.onDeviceAuthFailed && window.onDeviceAuthFailed()", null) } }
            })
        } else if (Build.VERSION.SDK_INT >= 28) {
            val prompt = BiometricPrompt.Builder(this)
                .setTitle("Desbloquear NIQ DESKTOP")
                .setSubtitle("Confirma con tu huella registrada")
                .setNegativeButton("Usar patrón o PIN", executor) { _, _ -> launchCredentialConfirmation() }
                .build()
            prompt.authenticate(CancellationSignal(), executor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = authResult(true, "Huella confirmada por Android")
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED) authResult(false, errString.toString())
                }
            })
        } else launchCredentialConfirmation()
    }

    private fun launchCredentialConfirmation() {
        val keyguard = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        val intent = keyguard.createConfirmDeviceCredentialIntent("Desbloquear NIQ DESKTOP", "Confirma tu patrón, PIN o contraseña")
        if (intent == null) authResult(false, "No hay credencial segura configurada.")
        else startActivityForResult(intent, credentialRequest)
    }

    private fun authResult(ok: Boolean, message: String) {
        val safe = JSONObject.quote(message)
        web.post { web.evaluateJavascript("window.onDeviceAuthResult && window.onDeviceAuthResult($ok,$safe)", null) }
    }

    private fun isHomeRoleHeld(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_HOME) == true
        } else {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolved = packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            resolved?.activityInfo?.packageName == packageName
        }
    }

    private fun requestHomeRole() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = getSystemService(RoleManager::class.java)
            if (roleManager?.isRoleAvailable(RoleManager.ROLE_HOME) == true) {
                startActivityForResult(roleManager.createRequestRoleIntent(RoleManager.ROLE_HOME), homeRoleRequest)
            } else {
                authResult(false, "Android no permite seleccionar un launcher en este dispositivo.")
            }
        } else {
            runCatching { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
                .onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
    }

    private fun requestDeviceAdmin() {
        val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent)
            putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Permite bloquear la pantalla cuando pulses Bloquear en NIQ DESKTOP.")
        }
        startActivityForResult(intent, adminRequest)
    }

    private fun lockDeviceNow() {
        val dpm = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
        if (dpm.isAdminActive(adminComponent)) dpm.lockNow() else {
            authResult(false, "Activa el permiso de administrador para bloquear la pantalla desde NIQ.")
            requestDeviceAdmin()
        }
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == homeRoleRequest) {
            val selected = isHomeRoleHeld()
            web.post { web.evaluateJavascript("window.onHomeRoleChanged && window.onHomeRoleChanged($selected)", null) }
            return
        }
        if (requestCode == credentialRequest) {
            authResult(resultCode == RESULT_OK, if (resultCode == RESULT_OK) "Identidad confirmada por Android" else "Autenticación cancelada o incorrecta.")
            return
        }
        if (requestCode == adminRequest) {
            val enabled = (getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager).isAdminActive(adminComponent)
            web.post { web.evaluateJavascript("window.onLockAdminChanged && window.onLockAdminChanged($enabled)", null) }
            return
        }
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        if (requestCode == folderRequest) contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        else if (requestCode == fileRequest) runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val name = uri.lastPathSegment?.substringAfterLast('/') ?: "Elemento seleccionado"
        val safeName = JSONObject.quote(name)
        val safeUri = JSONObject.quote(uri.toString())
        web.post { web.evaluateJavascript("window.onPickedFile && window.onPickedFile($safeName,$safeUri)", null) }
    }

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() { web.evaluateJavascript("window.showStartMenu && window.showStartMenu()", null) }
}

package com.leoniquin.niqdesktop

import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.media.AudioManager
import android.content.IntentFilter
import android.net.Uri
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
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.InputDevice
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
        web.settings.allowContentAccess = true
        web.settings.javaScriptCanOpenWindowsAutomatically = true
        web.settings.setSupportZoom(false)
        web.isFocusable = true
        web.isFocusableInTouchMode = true
        web.webViewClient = WebViewClient()
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                android.util.Log.d("NIQ-DESKTOP", "Console: " + message.message())
                return true
            }
        }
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
        @JavascriptInterface fun openUri(uriText: String) {
            runOnUiThread {
                runCatching {
                    val uri = Uri.parse(uriText)
                    val mime = contentResolver.getType(uri) ?: "*/*"
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "Abrir con"))
                }.onFailure {
                    android.util.Log.e("NIQ-DESKTOP", "No se pudo abrir el archivo", it)
                    android.widget.Toast.makeText(this@MainActivity, "No hay una aplicación compatible para abrir este archivo", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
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
        @JavascriptInterface fun requestNotificationAccess() { runOnUiThread { runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } } }
        @JavascriptInterface fun getNotifications(): String = NiqNotificationListenerService.snapshot()
        @JavascriptInterface fun clearNotifications() { runOnUiThread { NiqNotificationListenerService.clearAll() } }
        @JavascriptInterface fun batteryInfo(): String {
            val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra("level", -1) ?: -1
            val scale = intent?.getIntExtra("scale", 100) ?: 100
            val status = intent?.getIntExtra("status", -1) ?: -1
            val health = intent?.getIntExtra("health", -1) ?: -1
            val charging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING || status == android.os.BatteryManager.BATTERY_STATUS_FULL
            val healthText = when (health) { android.os.BatteryManager.BATTERY_HEALTH_GOOD -> "Estado correcto"; android.os.BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Temperatura elevada"; android.os.BatteryManager.BATTERY_HEALTH_DEAD -> "Batería agotada"; else -> "Estado de batería" }
            return JSONObject().put("level", if (level >= 0 && scale > 0) level * 100 / scale else JSONObject.NULL).put("charging", charging).put("health", healthText).toString()
        }
        @JavascriptInterface fun getVolume(): Int {
            val audio = getSystemService(AUDIO_SERVICE) as AudioManager
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            return audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
        }
        @JavascriptInterface fun setVolume(value: Int) {
            runOnUiThread {
                val audio = getSystemService(AUDIO_SERVICE) as AudioManager
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, (value.coerceIn(0, 100) * max / 100), 0)
            }
        }
        @JavascriptInterface fun getBrightness(): Int {
            val value = runCatching { Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrDefault(180)
            return value * 100 / 255
        }
        @JavascriptInterface fun setBrightness(value: Int): Boolean {
            if (!Settings.System.canWrite(this@MainActivity)) {
                runOnUiThread { runCatching { startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + packageName))) } }
                return false
            }
            return runCatching { Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, value.coerceIn(5, 100) * 255 / 100) }.getOrDefault(false)
        }
        @JavascriptInterface fun isDndEnabled(): Boolean {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            return nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        }
        @JavascriptInterface fun toggleDnd(): String {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            if (!nm.isNotificationPolicyAccessGranted) return "permission"
            nm.setInterruptionFilter(if (nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL) NotificationManager.INTERRUPTION_FILTER_NONE else NotificationManager.INTERRUPTION_FILTER_ALL)
            return "ok"
        }
        @JavascriptInterface fun requestDndAccess() { runOnUiThread { runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) } } }
        @JavascriptInterface fun hasNotificationAccess(): Boolean {
            val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
            return enabled.split(":").contains(ComponentName(this@MainActivity, NiqNotificationListenerService::class.java).flattenToString())
        }
        @JavascriptInterface fun deviceCapabilities(): String {
            val manager = getSystemService(DISPLAY_SERVICE) as DisplayManager
            val external = JSONArray()
            manager.displays.filter { it.displayId != Display.DEFAULT_DISPLAY }.forEach {
                external.put(JSONObject().put("id", it.displayId).put("name", it.name).put("width", it.mode.physicalWidth).put("height", it.mode.physicalHeight))
            }
            var keyboard = false
            var mouse = false
            InputDevice.getDeviceIds().forEach { id ->
                val input = InputDevice.getDevice(id) ?: return@forEach
                if (!input.isVirtual) {
                    if (input.keyboardType != InputDevice.KEYBOARD_TYPE_NONE) keyboard = true
                    if (input.sources and InputDevice.SOURCE_MOUSE == InputDevice.SOURCE_MOUSE) mouse = true
                }
            }
            return JSONObject().put("externalDisplays", external).put("keyboard", keyboard).put("mouse", mouse)
                .put("touchscreen", packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN))
                .put("externalDisplayConnected", external.length() > 0).toString()
        }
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

class NiqNotificationListenerService : android.service.notification.NotificationListenerService() {
    override fun onCreate() { super.onCreate(); instance = this }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }
    override fun onNotificationPosted(sbn: android.service.notification.StatusBarNotification) {
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty()
        val app = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() }.getOrDefault(sbn.packageName)
        synchronized(entries) {
            entries.removeAll { it.optString("key") == sbn.key }
            if (title.isNotBlank() || body.isNotBlank()) {
                entries.add(0, JSONObject().put("key", sbn.key).put("packageName", sbn.packageName).put("app", app).put("title", title).put("text", body))
                while (entries.size > 60) entries.removeAt(entries.lastIndex)
            }
        }
    }
    override fun onNotificationRemoved(sbn: android.service.notification.StatusBarNotification) {
        synchronized(entries) { entries.removeAll { it.optString("key") == sbn.key } }
    }
    companion object {
        private val entries = mutableListOf<JSONObject>()
        @Volatile private var instance: NiqNotificationListenerService? = null
        fun snapshot(): String = synchronized(entries) { JSONArray(entries).toString() }
        fun clearAll() {
            synchronized(entries) { entries.clear() }
            instance?.cancelAllNotifications()
        }
    }
}

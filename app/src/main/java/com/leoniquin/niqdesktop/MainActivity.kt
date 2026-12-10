package com.leoniquin.niqdesktop

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var web: WebView
    private val fileRequest = 4101
    private val folderRequest = 4102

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
        @JavascriptInterface
        fun getApps(): String {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            val result = JSONArray()
            apps.sortedBy { it.loadLabel(pm).toString().lowercase() }.forEach {
                val item = JSONObject()
                item.put("name", it.loadLabel(pm).toString())
                item.put("packageName", it.activityInfo.packageName)
                result.put(item)
            }
            return result.toString()
        }

        @JavascriptInterface
        fun launchApp(packageName: String) {
            runOnUiThread {
                packageManager.getLaunchIntentForPackage(packageName)?.let { startActivity(it) }
            }
        }

        @JavascriptInterface
        fun deviceInfo(): String {
            val memory = ActivityManager.MemoryInfo()
            (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(memory)
            val stat = StatFs(Environment.getDataDirectory().path)
            val freeBytes = stat.availableBytes
            val gb = freeBytes / (1024.0 * 1024.0 * 1024.0)
            val ramGb = memory.availMem / (1024.0 * 1024.0 * 1024.0)
            return JSONObject()
                .put("model", android.os.Build.MODEL)
                .put("android", android.os.Build.VERSION.RELEASE)
                .put("ram", String.format(java.util.Locale.US, "%.1f GB libres", ramGb))
                .put("storage", String.format(java.util.Locale.US, "%.1f GB libres", gb))
                .toString()
        }

        @JavascriptInterface
        fun pickFiles() {
            runOnUiThread {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivityForResult(intent, fileRequest)
            }
        }

        @JavascriptInterface
        fun pickFolder() {
            runOnUiThread {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                startActivityForResult(intent, folderRequest)
            }
        }

        @JavascriptInterface
        fun openSettings(kind: String) {
            runOnUiThread {
                val action = when (kind) {
                    "wifi" -> Settings.ACTION_WIFI_SETTINGS
                    "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                    "display" -> Settings.ACTION_DISPLAY_SETTINGS
                    "sound" -> Settings.ACTION_SOUND_SETTINGS
                    else -> Settings.ACTION_SETTINGS
                }
                runCatching { startActivity(Intent(action)) }
                    .onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }
        }
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        if (requestCode == folderRequest) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } else if (requestCode == fileRequest) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        val name = uri.lastPathSegment?.substringAfterLast('/') ?: "Elemento seleccionado"
        val safeName = org.json.JSONObject.quote(name)
        val safeUri = org.json.JSONObject.quote(uri.toString())
        web.post { web.evaluateJavascript("window.onPickedFile && window.onPickedFile($safeName,$safeUri)", null) }
    }

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() {
        web.evaluateJavascript("window.showStartMenu && window.showStartMenu()", null)
    }
}

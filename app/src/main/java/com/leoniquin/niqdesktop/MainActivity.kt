package com.leoniquin.niqdesktop

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var web: WebView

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
        fun deviceInfo(): String = JSONObject()
            .put("model", android.os.Build.MODEL)
            .put("android", android.os.Build.VERSION.RELEASE)
            .toString()
    }

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() {
        web.evaluateJavascript("window.showStartMenu && window.showStartMenu()", null)
    }
}

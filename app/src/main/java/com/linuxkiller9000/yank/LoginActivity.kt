package com.linuxkiller9000.yank

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * A real browser for one site, so a person can sign in the way they normally do.
 * When they are done, the cookies that login left behind are written to the
 * cookies.txt that yt-dlp reads. Nothing is scraped and no password is stored.
 */
class LoginActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progress: ProgressBar
    private lateinit var title: TextView

    private var siteName: String = ""
    private var hosts: ArrayList<String> = arrayListOf()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)

        siteName = intent.getStringExtra(EXTRA_SITE) ?: "this site"
        hosts = intent.getStringArrayListExtra(EXTRA_HOSTS) ?: arrayListOf()
        val url = intent.getStringExtra(EXTRA_URL) ?: "https://${hosts.firstOrNull() ?: "example.com"}"

        title = findViewById(R.id.login_title)
        progress = findViewById(R.id.login_progress)
        webView = findViewById(R.id.login_web)

        title.text = "Sign in to $siteName"

        val manager = CookieManager.getInstance()
        manager.setAcceptCookie(true)
        manager.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadsImagesAutomatically = true
            userAgentString = userAgentString.replace("; wv", "")
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                progress.visibility = View.GONE
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
            }
        }

        webView.loadUrl(url)

        findViewById<View>(R.id.login_cancel).setOnClickListener { finish() }
        findViewById<View>(R.id.login_done).setOnClickListener { save() }
    }

    private fun save() {
        findViewById<View>(R.id.login_done).isEnabled = false
        title.text = "Reading cookies…"
        Thread {
            val prefs = Prefs(this)
            val count = try {
                Cookies.write(this, prefs, Sites.Entry(siteName, hosts, Sites.State.NEEDS_LOGIN, ""))
            } catch (t: Throwable) {
                -1
            }
            runOnUiThread {
                when {
                    count > 0 -> {
                        android.widget.Toast.makeText(
                            this,
                            "Saved $count cookies for $siteName. Downloads from it will use them.",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                        setResult(RESULT_OK)
                        finish()
                    }
                    count == 0 -> {
                        title.text = "No cookies yet"
                        android.widget.Toast.makeText(
                            this,
                            "No cookies for $siteName yet. Finish signing in, then tap Done.",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                        findViewById<View>(R.id.login_done).isEnabled = true
                    }
                    else -> {
                        title.text = "Could not read cookies"
                        findViewById<View>(R.id.login_done).isEnabled = true
                    }
                }
            }
        }.start()
    }

    override fun onBackPressed() {
        if (this::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        if (this::webView.isInitialized) {
            webView.destroy()
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SITE = "site"
        const val EXTRA_URL = "url"
        const val EXTRA_HOSTS = "hosts"
    }
}

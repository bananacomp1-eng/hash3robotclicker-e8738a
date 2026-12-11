package com.bananacomp.hash3robotclicker

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.getSystemService
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** At most one active WebView; unsupported isolation never falls back to shared cookies. */
class BrowserWorkspaceActivity : AppCompatActivity() {
    private lateinit var repository: Hash3Repository
    private lateinit var root: View
    private lateinit var toolbar: MaterialToolbar
    private lateinit var library: View
    private lateinit var browser: View
    private lateinit var cards: LinearLayout
    private lateinit var host: FrameLayout
    private lateinit var address: TextInputEditText
    private lateinit var progress: LinearProgressIndicator
    private lateinit var errorPanel: View
    private lateinit var errorText: TextView
    private lateinit var capability: TextView
    private lateinit var add: MaterialButton
    private var profiles = emptyList<BrowserProfileEntity>()
    private var web: WebView? = null
    private var activeId: String? = null
    private var pendingId: String? = null
    private var supported = false
    private var loaded = false
    private var failed = false
    private var busy = false
    private var lastUrl: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_browser_workspace)
        repository = Hash3Repository.get(this)
        root = findViewById(R.id.browser_root)
        toolbar = findViewById(R.id.browser_toolbar)
        library = findViewById(R.id.profile_library)
        browser = findViewById(R.id.browser_panel)
        cards = findViewById(R.id.profile_cards)
        host = findViewById(R.id.web_host)
        address = findViewById(R.id.browser_address)
        progress = findViewById(R.id.page_progress)
        errorPanel = findViewById(R.id.page_error_panel)
        errorText = findViewById(R.id.page_error_text)
        capability = findViewById(R.id.profile_capability)
        add = findViewById(R.id.add_profile)
        WorkspaceUi.insets(root)
        supported = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)
        capability.setText(if (supported) R.string.profile_supported else R.string.profile_unsupported)
        add.isEnabled = false
        toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        add.setOnClickListener { edit(null) }
        findViewById<View>(R.id.show_profiles).setOnClickListener { showLibrary() }
        findViewById<View>(R.id.browser_back).setOnClickListener { web?.let { if (it.canGoBack()) it.goBack() } }
        findViewById<View>(R.id.browser_forward).setOnClickListener { web?.let { if (it.canGoForward()) it.goForward() } }
        findViewById<View>(R.id.browser_reload).setOnClickListener { retry() }
        findViewById<View>(R.id.page_retry).setOnClickListener { retry() }
        findViewById<View>(R.id.browser_go).setOnClickListener { submit() }
        address.setOnEditorActionListener { _, action, event ->
            if (action == android.view.inputmethod.EditorInfo.IME_ACTION_GO ||
                (event?.keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_UP)) {
                submit(); true
            } else false
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (browser.isVisible) {
                    val current = web
                    if (current?.canGoBack() == true) current.goBack() else showLibrary()
                } else finish()
            }
        })
        pendingId = savedInstanceState?.getString(STATE_PROFILE) ?: intent.getStringExtra(EXTRA_PROFILE_ID)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    repository.profiles.collect {
                        profiles = it
                        loaded = true
                        findViewById<View>(R.id.library_loading).isVisible = false
                        render()
                        pendingId?.let { id ->
                            pendingId = null
                            val profile = profiles.firstOrNull { p -> p.id == id }
                            if (profile == null) message(getString(R.string.profile_missing)) else open(profile)
                        }
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    loaded = false
                    findViewById<View>(R.id.library_loading).isVisible = false
                    capability.setText(R.string.profile_database_error)
                    add.isEnabled = false
                    message(getString(R.string.browser_operation_failed))
                }
            }
        }
    }

    private fun render() {
        findViewById<TextView>(R.id.profile_count).text = getString(R.string.profile_count_format, profiles.size, Hash3Repository.MAX_PROFILES)
        findViewById<View>(R.id.profile_empty).isVisible = loaded && profiles.isEmpty()
        add.isEnabled = loaded && supported && !busy && profiles.size < Hash3Repository.MAX_PROFILES
        cards.removeAllViews()
        profiles.forEach { profile ->
            val card = layoutInflater.inflate(R.layout.item_browser_profile, cards, false)
            card.findViewById<TextView>(R.id.profile_name).text = profile.name
            card.findViewById<TextView>(R.id.profile_url).text = profile.homeUrl
            card.findViewById<TextView>(R.id.profile_status).setText(if (activeId == profile.id && web != null && browser.isVisible) R.string.profile_open else R.string.profile_saved)
            card.findViewById<MaterialButton>(R.id.profile_open_button).apply {
                isEnabled = supported && !busy
                contentDescription = getString(R.string.open_profile_description, profile.name)
                setOnClickListener { open(profile) }
            }
            card.findViewById<View>(R.id.profile_edit_button).apply {
                isEnabled = !busy
                contentDescription = getString(R.string.edit_profile_description, profile.name)
                setOnClickListener { edit(profile) }
            }
            card.findViewById<View>(R.id.profile_delete_button).apply {
                isEnabled = !busy
                contentDescription = getString(R.string.delete_profile_description, profile.name)
                setOnClickListener { delete(profile) }
            }
            cards.addView(card)
        }
    }

    private fun edit(profile: BrowserProfileEntity?) {
        if (busy || (profile == null && !supported)) return
        val form = layoutInflater.inflate(R.layout.dialog_browser_profile, null)
        val name = form.findViewById<TextInputEditText>(R.id.edit_profile_name)
        val url = form.findViewById<TextInputEditText>(R.id.edit_profile_url)
        val nameLayout = form.findViewById<TextInputLayout>(R.id.edit_profile_name_layout)
        val urlLayout = form.findViewById<TextInputLayout>(R.id.edit_profile_url_layout)
        name.setText(profile?.name.orEmpty())
        url.setText(profile?.homeUrl.orEmpty())
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (profile == null) R.string.new_profile_title else R.string.edit_profile_title)
            .setView(form).setNegativeButton(R.string.browser_cancel, null)
            .setPositiveButton(R.string.browser_save, null).create()
        dialog.setOnShowListener {
            val positive = dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
            val negative = dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)
            positive.setOnClickListener {
                nameLayout.error = null
                urlLayout.error = null
                val clean = name.text?.toString()?.trim().orEmpty()
                if (clean.length !in 1..80) {
                    nameLayout.error = getString(R.string.profile_name_invalid)
                    return@setOnClickListener
                }
                val safe = try { Hash3Repository.safeHttpsUrl(url.text?.toString().orEmpty()) }
                catch (_: IllegalArgumentException) {
                    urlLayout.error = getString(R.string.browser_invalid_url)
                    return@setOnClickListener
                }
                busy = true
                positive.isEnabled = false
                negative.isEnabled = false
                dialog.setCancelable(false)
                render()
                lifecycleScope.launch {
                    try {
                        if (profile == null) repository.createProfile(clean, safe)
                        else repository.updateProfile(profile.id, clean, safe)
                        dialog.dismiss()
                        message(getString(R.string.profile_saved_message))
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        urlLayout.error = operationError(error)
                        positive.isEnabled = true
                        negative.isEnabled = true
                        dialog.setCancelable(true)
                    } finally {
                        busy = false
                        if (!isDestroyed) render()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun delete(profile: BrowserProfileEntity) {
        if (busy) return
        MaterialAlertDialogBuilder(this).setTitle(R.string.delete_profile_title)
            .setMessage(getString(R.string.delete_profile_body, profile.name))
            .setNegativeButton(R.string.browser_cancel, null)
            .setPositiveButton(R.string.browser_delete) { _, _ ->
                busy = true
                render()
                lifecycleScope.launch {
                    try {
                        repository.deleteUnreferencedProfile(profile.id)
                        if (activeId == profile.id) {
                            destroyWeb()
                            showLibrary()
                        }
                        val removed = supported && runCatching {
                            ProfileStore.getInstance().deleteProfile(profile.storageKey)
                        }.getOrDefault(false)
                        message(getString(if (removed) R.string.profile_deleted_message else R.string.profile_storage_retained))
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        message(operationError(error))
                    } finally {
                        busy = false
                        if (!isDestroyed) render()
                    }
                }
            }.show()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun open(profile: BrowserProfileEntity) {
        if (!supported) {
            message(getString(R.string.profile_unsupported))
            return
        }
        if (busy) return
        if (activeId == profile.id && web != null) {
            showBrowser(profile.name)
            return
        }
        destroyWeb()
        var created: WebView? = null
        try {
            ProfileStore.getInstance().getOrCreateProfile(profile.storageKey)
            val view = WebView(this)
            created = view
            WebViewCompat.setProfile(view, profile.storageKey)
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                mediaPlaybackRequiresUserGesture = true
            }
            if (Build.VERSION.SDK_INT >= 26) {
                view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            }
            view.contentDescription = getString(R.string.web_content_description, profile.name)
            view.webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (view !== web) return
                    progress.progress = newProgress
                    progress.isVisible = newProgress < 100 && !failed
                }
            }
            view.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val safe = runCatching { Hash3Repository.safeHttpsUrl(request.url.toString()) }.isSuccess
                    if (!safe && view === web) message(getString(R.string.browser_blocked_navigation))
                    return !safe
                }

                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                    if (view !== web) return
                    if (url == null || runCatching { Hash3Repository.safeHttpsUrl(url) }.isFailure) {
                        view.stopLoading()
                        pageError(R.string.browser_blocked_navigation)
                        return
                    }
                    failed = false
                    errorPanel.isVisible = false
                    progress.isVisible = true
                    lastUrl = url
                    address.setText(url)
                    navigation()
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    if (view !== web) return
                    progress.isVisible = false
                    navigation()
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (view === web && request.isForMainFrame) pageError(R.string.browser_load_error)
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: android.webkit.WebResourceResponse) {
                    if (view === web && request.isForMainFrame && response.statusCode >= 400) pageError(R.string.browser_http_error)
                }

                override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                    handler.cancel()
                    if (view === web) pageError(R.string.browser_tls_error)
                }

                override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                    if (view === web) {
                        destroyWeb()
                        showLibrary()
                        message(getString(R.string.browser_renderer_error))
                    }
                    return true
                }
            }
            web = view
            activeId = profile.id
            host.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            showBrowser(profile.name)
            load(profile.homeUrl)
        } catch (_: Exception) {
            if (created !== web) created?.destroy()
            destroyWeb()
            showLibrary()
            message(getString(R.string.profile_open_failed))
        }
        render()
    }

    private fun submit() {
        val input = address.text?.toString()?.trim().orEmpty()
        if (input.isEmpty()) {
            message(getString(R.string.browser_invalid_url))
            return
        }
        val candidate = if (!input.contains(':') && (input.any { it.isWhitespace() } || (!input.contains('.') && !input.contains('/')))) {
            "https://duckduckgo.com/?q=" + URLEncoder.encode(input, "UTF-8")
        } else input
        try {
            val safe = Hash3Repository.safeHttpsUrl(candidate)
            hideKeyboard()
            load(safe)
        } catch (_: IllegalArgumentException) {
            message(getString(R.string.browser_invalid_url))
        }
    }

    private fun load(url: String) {
        val view = web ?: return
        val safe = Hash3Repository.safeHttpsUrl(url)
        failed = false
        errorPanel.isVisible = false
        progress.progress = 0
        progress.isVisible = true
        lastUrl = safe
        address.setText(safe)
        view.loadUrl(safe)
    }

    private fun retry() {
        if (failed) lastUrl?.let { load(it) } else web?.reload()
    }

    private fun pageError(resource: Int) {
        failed = true
        progress.isVisible = false
        errorText.setText(resource)
        errorPanel.isVisible = true
        navigation()
    }

    private fun navigation() {
        findViewById<View>(R.id.browser_back).isEnabled = web?.canGoBack() == true
        findViewById<View>(R.id.browser_forward).isEnabled = web?.canGoForward() == true
    }

    private fun showBrowser(name: String) {
        library.isVisible = false
        browser.isVisible = true
        toolbar.title = name
        toolbar.setSubtitle(R.string.profile_isolated_subtitle)
        web?.onResume()
        navigation()
    }

    private fun hideKeyboard() {
        getSystemService<InputMethodManager>()?.hideSoftInputFromWindow(address.windowToken, 0)
        address.clearFocus()
    }

    private fun showLibrary() {
        hideKeyboard()
        web?.onPause()
        library.isVisible = true
        browser.isVisible = false
        toolbar.setTitle(R.string.browser_workspace_title)
        toolbar.setSubtitle(R.string.browser_workspace_subtitle)
        render()
    }

    private fun destroyWeb() {
        val old = web
        web = null
        activeId = null
        lastUrl = null
        old?.let {
            host.removeView(it)
            it.stopLoading()
            it.webChromeClient = null
            it.webViewClient = WebViewClient()
            it.destroy()
        }
    }

    private fun message(text: String) {
        if (!isFinishing && !isDestroyed) WorkspaceUi.message(root, text)
    }

    private fun operationError(error: Exception): String =
        if (error is IllegalArgumentException) error.message ?: getString(R.string.browser_operation_failed)
        else getString(R.string.browser_operation_failed)

    override fun onSaveInstanceState(outState: Bundle) {
        if (browser.isVisible) outState.putString(STATE_PROFILE, activeId)
        super.onSaveInstanceState(outState)
    }

    override fun onPause() {
        web?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::browser.isInitialized && browser.isVisible) web?.onResume()
    }

    override fun onDestroy() {
        destroyWeb()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PROFILE_ID = "browser_profile_id"
        private const val STATE_PROFILE = "active_browser_profile"
    }
}

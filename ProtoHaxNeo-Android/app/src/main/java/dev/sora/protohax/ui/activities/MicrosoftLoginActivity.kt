package dev.sora.protohax.ui.activities

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContract
import com.google.gson.JsonParser
import dev.sora.protohax.R
import dev.sora.protohax.relay.Account
import dev.sora.protohax.relay.AccountManager
import dev.sora.relay.session.listener.xbox.MsaDeviceCodeLogin
import dev.sora.relay.session.listener.xbox.RelayListenerXboxLogin
import dev.sora.relay.session.listener.xbox.XboxDeviceInfo
import dev.sora.relay.session.listener.xbox.XboxGamerTagException
import dev.sora.relay.utils.base64Decode
import dev.sora.relay.utils.logError
import org.cloudburstmc.protocol.bedrock.util.EncryptionUtils
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.random.nextInt

/**
 * 微软登录：OAuth 2.0 设备码（校验码）流程。
 *
 * 不再使用内嵌 WebView（微软已禁止 WebView 内完成 MSA 登录）。流程：
 * 1. 后台向 login.live.com 申请 8 位校验码；
 * 2. 界面显示校验码，并用系统浏览器打开 https://www.microsoft.com/link?otc=<code>；
 * 3. 用户在浏览器完成登录后，后台轮询拿到 access_token / refresh_token；
 * 4. 通过完整 Xbox Live SISU 认证链取回玩家名，保存账号。
 */
class MicrosoftLoginActivity : Activity() {

    private lateinit var device: XboxDeviceInfo
    private lateinit var statusView: TextView
    private lateinit var codeView: TextView
    private lateinit var linkView: TextView
    private lateinit var openBrowserButton: Button
    private lateinit var retryButton: Button

    @Volatile
    private var currentCode: MsaDeviceCodeLogin.DeviceCode? = null

    @Volatile
    private var loginThread: Thread? = null

    @Volatile
    private var loginGeneration = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_microsoft_login)
        setResult(RESULT_CANCELED)

        statusView = findViewById(R.id.status)
        codeView = findViewById(R.id.code)
        linkView = findViewById(R.id.link)
        openBrowserButton = findViewById(R.id.open_browser)
        retryButton = findViewById(R.id.retry_login)

        device = intent.extras?.getString(EXTRAS_KEY_DEVICE_TYPE)?.let { XboxDeviceInfo.devices[it] } ?: run {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        openBrowserButton.setOnClickListener {
            currentCode?.let { openBrowser(it) }
        }
        retryButton.setOnClickListener { beginLogin() }

        beginLogin()
    }

    private fun beginLogin() {
        val oldThread = loginThread
        loginThread = null
        oldThread?.interrupt()

        val generation = ++loginGeneration
        currentCode = null
        statusView.text = getString(R.string.microsoft_login_requesting)
        codeView.text = ""
        linkView.text = ""
        openBrowserButton.visibility = View.GONE
        retryButton.visibility = View.GONE

        val newThread = thread {
            try {
                val code = MsaDeviceCodeLogin.requestDeviceCode(device)
                if (generation != loginGeneration) return@thread
                currentCode = code
                runOnUiThread {
                    if (generation != loginGeneration || isFinishing) return@runOnUiThread
                    statusView.text = getString(R.string.microsoft_login_enter_code)
                    codeView.text = code.userCode
                    linkView.text = code.verificationUri
                    openBrowserButton.visibility = View.VISIBLE
                    retryButton.visibility = View.VISIBLE
                    openBrowser(code)
                }

                val token = MsaDeviceCodeLogin.awaitToken(device, code) { _, remaining ->
                    runOnUiThread {
                        if (generation == loginGeneration && !isFinishing) {
                            statusView.text = getString(R.string.microsoft_login_waiting, remaining)
                        }
                    }
                }
                if (generation != loginGeneration || isFinishing) return@thread

                runOnUiThread {
                    if (generation == loginGeneration && !isFinishing) {
                        statusView.text = getString(R.string.microsoft_login_loading_account)
                    }
                }

                // 通过完整 Xbox Live / SISU 认证链拿玩家名
                val identityToken = RelayListenerXboxLogin.fetchIdentityToken(token.accessToken, device)
                val username = getUsernameFromChain(
                    RelayListenerXboxLogin.fetchRawChain(identityToken, EncryptionUtils.createKeyPair().public).readText()
                )

                val account = Account(username, device, token.refreshToken)
                while (AccountManager.accounts.any { it.remark == account.remark }) {
                    account.remark += Random.nextInt(0..9)
                }
                AccountManager.accounts.add(account)
                AccountManager.save()

                runOnUiThread {
                    if (generation == loginGeneration && !isFinishing) {
                        setResult(RESULT_OK)
                        finish()
                    }
                }
            } catch (t: Throwable) {
                if (generation != loginGeneration) return@thread
                logError("obtain access token", t)
                runOnUiThread {
                    if (generation == loginGeneration && !isFinishing) {
                        statusView.text = getString(R.string.microsoft_login_failed, t.message ?: t.toString())
                        retryButton.visibility = View.VISIBLE
                        if (currentCode != null) openBrowserButton.visibility = View.VISIBLE
                        if (t is XboxGamerTagException) {
                            runCatching { openUrl(t.sisuStartUrl) }
                        }
                    }
                }
            } finally {
                if (loginThread === Thread.currentThread()) loginThread = null
            }
        }
        loginThread = newThread
    }

    private fun openBrowser(code: MsaDeviceCodeLogin.DeviceCode) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(code.browserUrl)))
        } catch (e: ActivityNotFoundException) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(code.verificationUri)))
            } catch (t: Throwable) {
                statusView.text = getString(R.string.microsoft_login_no_browser, code.verificationUri, code.userCode)
            }
        }
    }

    @Throws(ActivityNotFoundException::class)
    private fun openUrl(url: String) {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    override fun onDestroy() {
        if (isFinishing) {
            loginGeneration++
            loginThread?.interrupt()
            loginThread = null
        }
        super.onDestroy()
    }

    private fun getUsernameFromChain(chains: String): String {
        val body = JsonParser.parseString(chains).asJsonObject.getAsJsonArray("chain")
        for (chain in body) {
            val chainBody = JsonParser.parseString(base64Decode(chain.asString.split(".")[1]).toString(Charsets.UTF_8)).asJsonObject
            if (chainBody.has("extraData")) {
                val extraData = chainBody.getAsJsonObject("extraData")
                return extraData.get("displayName").asString
            }
        }
        error("no username found")
    }

    class LauncherContract : ActivityResultContract<XboxDeviceInfo, Boolean>() {
        override fun createIntent(context: Context, input: XboxDeviceInfo): Intent {
            return Intent(context, MicrosoftLoginActivity::class.java).apply {
                putExtra(EXTRAS_KEY_DEVICE_TYPE, input.deviceType)
            }
        }

        override fun parseResult(resultCode: Int, intent: Intent?): Boolean {
            return resultCode == RESULT_OK
        }
    }

    companion object {
        const val EXTRAS_KEY_DEVICE_TYPE = "device"
    }
}
package com.wmods.wppenhacer.xposed.features.general

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Handler
import android.text.TextUtils
import androidx.core.content.ContextCompat
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.WppCore
import com.wmods.wppenhacer.xposed.core.components.FMessageWpp
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator
import com.wmods.wppenhacer.xposed.utils.ReflectionUtils
import com.wmods.wppenhacer.xposed.utils.Utils
import com.wmods.wppenhacer.xposed.utils.YukiLog
import org.luckypray.dexkit.query.enums.StringMatchType

class Tasker(loader: ClassLoader, preferences: SharedPreferences) : Feature(loader, preferences) {

    override fun getPluginName(): String {
        return "Tasker"
    }

    @Throws(Throwable::class)
    override fun doHook() {
        taskerEnabled = xprefs.getBoolean("tasker", false)
        if (!taskerEnabled) return

        hookReceiveMessage()
        hookOwnSentMessage()
        registerSenderMessage()
    }

    private fun hookOwnSentMessage() {
        val messageJobMethod = Unobfuscator.loadBlueOnReplayMessageJobMethod(classLoader)
        val messageSendClass = Unobfuscator.findFirstClassUsingName(
            classLoader,
            StringMatchType.EndsWith,
            "SendE2EMessageJob"
        )
        messageJobMethod.hook {
            before {
                val job = instance
                if (!messageSendClass.isInstance(job)) return@before
                if (ReflectionUtils.getIntField(job, "retryCount") != 0) return@before
                val rawJid = ReflectionUtils.getObjectField(job, "jid") as? String ?: return@before
                val messageId = ReflectionUtils.getObjectField(job, "id") as? String ?: return@before
                val userJid = FMessageWpp.UserJid(rawJid)
                if (userJid.isNull || userJid.isStatus || userJid.isNewsletter) return@before
                Utils.databaseExecutor.execute {
                    val fMsg = FMessageWpp.Key(messageId, userJid, true).fMessage ?: return@execute
                    val msg = fMsg.messageStr
                    if (msg.isNullOrEmpty()) return@execute
                    val name = WppCore.getContactName(userJid)
                    val intent = Intent("com.wmods.wppenhacer.OWN_MESSAGE_SENT")
                    intent.putExtra("number", userJid.phoneNumber)
                    intent.putExtra("name", name)
                    intent.putExtra("message", msg)
                    intent.putExtra("group", userJid.isGroup)
                    Utils.application.sendBroadcast(intent)
                }
            }
        }
    }

    private fun registerSenderMessage() {
        val filter = IntentFilter("com.wmods.wppenhacer.MESSAGE_SENT")
        ContextCompat.registerReceiver(
            Utils.application, SenderMessageBroadcastReceiver(), filter,
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    @Throws(Throwable::class)
    private fun hookReceiveMessage() {
        val method = Unobfuscator.loadReceiptMethod(classLoader)

        method.hook {
            before {
                if (args[4] == "sender" || args[1] == null || args[3] == null) return@before
                val fMsg = FMessageWpp.Key(args[3]).fMessage ?: return@before
                val userJid = fMsg.key.remoteJid
                val number = userJid.phoneNumber ?: return@before
                val msg = fMsg.messageStr ?: return@before
                if (TextUtils.isEmpty(msg) || userJid.isStatus) return@before
                Utils.databaseExecutor.execute {
                    val name = WppCore.getContactName(userJid)
                    Handler(Utils.application.mainLooper).post {
                        val intent = Intent("com.wmods.wppenhacer.MESSAGE_RECEIVED")
                        intent.putExtra("number", number)
                        intent.putExtra("name", name)
                        intent.putExtra("message", msg)
                        Utils.application.sendBroadcast(intent)
                    }
                }
            }
        }
    }

    companion object {
        @Volatile
        private var taskerEnabled = false

        @JvmStatic
        fun sendTaskerEvent(name: String?, number: String?, event: String) {
            if (!taskerEnabled) return

            val intent = Intent("com.wmods.wppenhacer.EVENT")
            intent.putExtra("name", name)
            intent.putExtra("number", number)
            intent.putExtra("event", event)
            Utils.application.sendBroadcast(intent)
        }
    }

    class SenderMessageBroadcastReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            YukiLog.log("Message sent")
            var number = intent.getStringExtra("number")
            if (number == null) {
                number = intent.getLongExtra("number", 0).toString()
                number = if (number == "0") null else number
            }
            val message = intent.getStringExtra("message")
            if (number == null || message == null) return
            number = number.replace("\\D".toRegex(), "")
            WppCore.sendMessage(number, message)
        }
    }
}

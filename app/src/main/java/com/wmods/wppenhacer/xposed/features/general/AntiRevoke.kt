package com.wmods.wppenhacer.xposed.features.general

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import com.highcapable.yukihookapi.hook.param.HookParam
import com.wmods.wppenhacer.R
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.WppCore
import com.wmods.wppenhacer.xposed.core.components.FMessageWpp
import com.wmods.wppenhacer.xposed.core.components.FStatusWpp
import com.wmods.wppenhacer.xposed.core.components.StatusItemWpp
import com.wmods.wppenhacer.xposed.core.components.WaContactWpp
import com.wmods.wppenhacer.xposed.core.db.DelMessageStore
import com.wmods.wppenhacer.xposed.core.db.MessageStore
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator
import com.wmods.wppenhacer.xposed.core.devkit.UnobfuscatorCache
import com.wmods.wppenhacer.xposed.features.listeners.ConversationItemListener
import com.wmods.wppenhacer.xposed.utils.ReflectionUtils
import com.wmods.wppenhacer.xposed.utils.Utils
import com.wmods.wppenhacer.xposed.utils.YukiLog
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.text.DateFormat
import java.util.Collections
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

class AntiRevoke(loader: ClassLoader, preferences: SharedPreferences) :
    Feature(loader, preferences) {

    companion object {
        private const val FIELD_ORIGINAL_DATE_TEXT = "originalMessage"
        private const val FIELD_DECORATED_DATE_TEXT = "decoratedMessage"
        private const val FIELD_BOUND_MESSAGE_ID = "revokeBoundMessageId"
        private const val FIELD_ORIGINAL_CLICKABLE = "revokeOriginalClickable"
        private const val FIELD_DELETED_DRAWABLE = "revokeDeletedDrawable"
        private const val MAX_ALERTED_REVOCATIONS = 256

        private val messageRevokedMap = ConcurrentHashMap<String, MutableSet<String>>()

        private val dateFormatThreadLocal = ThreadLocal.withInitial {
            DateFormat.getDateTimeInstance(
                DateFormat.SHORT,
                DateFormat.SHORT,
                Utils.application.resources.configuration.locales[0]
            )
        }

        private const val ORIGINAL_KEY_RECHECK_INTERVAL_MS = 30_000L
        private const val MISSING_ORIGINAL_KEY_CACHE_SIZE = 2048

        private val originalMessageKeyCache = ConcurrentHashMap<Long, String>()
        private val missingOriginalKeyCheckedAt =
            LruCache<Long, Long>(MISSING_ORIGINAL_KEY_CACHE_SIZE)
        private val revokedTimestampCache = ConcurrentHashMap<String, Long>()
        private val loadedRevokedJids = ConcurrentHashMap.newKeySet<String>()
        private val loadingRevokedJids = ConcurrentHashMap.newKeySet<String>()

        private val alertedRevocations: MutableSet<String> = Collections.synchronizedSet(
            Collections.newSetFromMap(
                object : LinkedHashMap<String, Boolean>() {
                    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean {
                        return size > MAX_ALERTED_REVOCATIONS
                    }
                }
            )
        )

        private const val STATUS_REVOKE_DIDNT_STORE = 3

        private fun blockedStatusRevokeResult(returnType: Class<*>): Any? {
            return when {
                Enum::class.java.isAssignableFrom(returnType) -> {
                    val constants = returnType.declaredFields
                        .filter { Modifier.isStatic(it.modifiers) && it.type == returnType }
                        .mapNotNull { field ->
                            field.isAccessible = true
                            field.get(null) as? Enum<*>
                        }
                        .sortedBy { it.ordinal }
                    (constants.firstOrNull { it.name == "DIDNT_STORE" }
                        ?: constants.getOrNull(3)
                        ?: constants.lastOrNull())
                }

                // Boxed form of the store result enum, where 0 means STORED and 3 DIDNT_STORE.
                returnType == Int::class.javaObjectType -> STATUS_REVOKE_DIDNT_STORE
                returnType == Int::class.javaPrimitiveType -> 0
                returnType == Boolean::class.javaPrimitiveType || returnType == Boolean::class.javaObjectType -> false
                else -> null
            }
        }

        private fun blockedMessageRevokeResult(returnType: Class<*>): Any? {
            val constructor = returnType.constructors[0]
            val params = ReflectionUtils.initArray(constructor.parameterTypes)
            constructor.parameterTypes.forEachIndexed { index, type ->
                if (type.isPrimitive) return@forEachIndexed
                try {
                    val noneClass = Unobfuscator.loadNoneIncomingAckClass(
                        returnType.classLoader ?: Utils.application.classLoader,
                        type
                    )
                    params[index] = noneClass.declaredFields
                        .first { it.type == noneClass && Modifier.isStatic(it.modifiers) }
                        .apply { isAccessible = true }
                        .get(null)
                } catch (_: Throwable) {
                }
            }
            return constructor.newInstance(*params)
        }

        private fun findObjectFMessage(param: HookParam): FMessageWpp? {
            val safeArgs = param.args?.filterNotNull() ?: return null
            safeArgs.firstOrNull { FMessageWpp.TYPE.isInstance(it) }?.let { return FMessageWpp(it) }
            val arg0 = param.args?.getOrNull(0) ?: return null
            val statusItem = StatusItemWpp.from(arg0) ?: return null
            return statusItem.fMessage
        }


        private fun getRevokedMessagesForJid(fMessage: FMessageWpp): MutableSet<String> {
            val chatKey = fMessage.key.remoteJid.chatKey ?: return ConcurrentHashMap.newKeySet()
            return messageRevokedMap.computeIfAbsent(chatKey) {
                ConcurrentHashMap.newKeySet()
            }
        }

        private fun loadRevokedMessagesForJid(fMessage: FMessageWpp) {
            val remoteJid = fMessage.key.remoteJid
            val chatKey = remoteJid.chatKey ?: return
            if (loadedRevokedJids.contains(chatKey)) return
            getRevokedMessagesForJid(fMessage).addAll(
                DelMessageStore.getInstance(Utils.application)
                    .getMessagesByChat(remoteJid.lidRawString, remoteJid.pnRawString)
            )
            loadedRevokedJids.add(chatKey)
        }

        private fun isOriginalKeyLookupFresh(rowId: Long): Boolean {
            if (originalMessageKeyCache.containsKey(rowId)) return true
            val checkedAt = missingOriginalKeyCheckedAt.get(rowId) ?: return false
            return SystemClock.elapsedRealtime() - checkedAt < ORIGINAL_KEY_RECHECK_INTERVAL_MS
        }

        private fun lookupOriginalMessageKey(rowId: Long): String? {
            originalMessageKeyCache[rowId]?.let { return it }
            if (isOriginalKeyLookupFresh(rowId)) return null
            val originalKey = MessageStore.getInstance().getOriginalMessageKey(rowId)
            if (originalKey.isEmpty()) {
                missingOriginalKeyCheckedAt.put(rowId, SystemClock.elapsedRealtime())
                return null
            }
            originalMessageKeyCache[rowId] = originalKey
            missingOriginalKeyCheckedAt.remove(rowId)
            return originalKey
        }

        private fun ensureRevokedMessagesLoaded(fMessage: FMessageWpp) {
            val chatKey = fMessage.key.remoteJid.chatKey ?: return
            if (loadedRevokedJids.contains(chatKey) || !loadingRevokedJids.add(chatKey)) return
            Utils.databaseExecutor.execute {
                try {
                    loadRevokedMessagesForJid(fMessage)
                } catch (t: Throwable) {
                    YukiLog.log(t)
                } finally {
                    loadingRevokedJids.remove(chatKey)
                }
            }
        }

        private fun persistRevokedMessage(fMessage: FMessageWpp, messageID: String) {
            val remoteJid = fMessage.key.remoteJid
            getRevokedMessagesForJid(fMessage).add(messageID)
            DelMessageStore.getInstance(Utils.application).insertMessage(
                remoteJid.lidRawString,
                remoteJid.pnRawString,
                messageID,
                System.currentTimeMillis()
            )
        }

        private fun persistStatusRevokeWithoutFMessage(fStatusKey: FStatusWpp.FStatusKey) {
            val remoteJid = fStatusKey.remoteJid
            val chatKey = remoteJid.chatKey ?: return
            messageRevokedMap.computeIfAbsent(chatKey) { ConcurrentHashMap.newKeySet() }
                .add(fStatusKey.messageID)
            Utils.databaseExecutor.execute {
                DelMessageStore.getInstance(Utils.application).insertMessage(
                    remoteJid.lidRawString,
                    remoteJid.pnRawString,
                    fStatusKey.messageID,
                    System.currentTimeMillis()
                )
            }
        }
    }

    private class RevocationAlertData(
        val remoteJid: FMessageWpp.UserJid,
        val userJid: FMessageWpp.UserJid,
        val deletedAdminUser: Any?
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun doHook() {
        WppCore.addListenerActivity { activity, type ->
            if (activity.javaClass.simpleName == "Conversation" &&
                type == WppCore.ActivityChangeState.ChangeType.DESTROYED
            ) {
                originalMessageKeyCache.clear()
                revokedTimestampCache.clear()
            }
        }

        val antiRevokeMessageMethod = Unobfuscator.loadAntiRevokeMessageMethod(classLoader)
        val unknownStatusPlaybackMethod = Unobfuscator.loadUnknownStatusPlaybackMethod(classLoader)
        val statusPlaybackClass = Unobfuscator.loadStatusPlaybackViewClass(classLoader)
        val antiRevokeFStatusMethod = Unobfuscator.loadAntiRevokeFStatusMethod(classLoader)

        antiRevokeFStatusMethod.hook {
            before {
                val targetKey = args.lastOrNull { FStatusWpp.FStatusKey.TYPE.isInstance(it) }
                    ?: return@before
                val fStatusKey = FStatusWpp.FStatusKey(targetKey)
                val fstatus = fStatusKey.fStatus ?: return@before
                val fMessage = fstatus.fMessage
                if (fMessage == null) {
                    val revokeMode = xprefs.getString("antirevokestatus", "0")?.toIntOrNull() ?: 0
                    if (!fStatusKey.isFromMe && revokeMode != 0) {
                        persistStatusRevokeWithoutFMessage(fStatusKey)
                        result = blockedStatusRevokeResult(method.returnType)
                    }
                    return@before
                }
                if (!fStatusKey.isFromMe && handleRevocationAttempt(
                        fMessage,
                        fStatusKey.messageID
                    ) != 0
                ) {
                    result = blockedStatusRevokeResult((method as Method).returnType)
                }
            }
        }

        antiRevokeMessageMethod!!.hook {
            before {
                val args = args ?: return@before
                val fMessageObj = ReflectionUtils.getArg(args, FMessageWpp.TYPE, 0)
                if (fMessageObj == null) {
                    logDebug("FMessageObj is null in revoke!")
                    return@before
                }
                val fMessage = FMessageWpp(fMessageObj)
                val messageKey = fMessage.key
                val deviceJid = fMessage.deviceJid
                val messageId = revokeTargetId(fMessage.getObject())
                if (messageId.isNullOrEmpty()) return@before

                val shouldIntercept = if (messageKey.remoteJid.isGroup) {
                    (!messageKey.isFromMe || deviceJid != null) &&
                        handleRevocationAttempt(fMessage, messageId) != 0
                } else {
                    !messageKey.isFromMe && handleRevocationAttempt(fMessage, messageId) != 0
                }
                if (shouldIntercept) {
                    val method = method as Method
                    result = if (method.returnType != Boolean::class.javaPrimitiveType && method.returnType != Boolean::class.javaObjectType) {
                        blockedMessageRevokeResult(method.returnType)
                    } else {
                        true
                    }
                }
            }
        }

        ConversationItemListener.addListener(object : ConversationItemListener.OnConversationItemListener {
            override fun onItemBind(fMessage: FMessageWpp, view: ViewGroup) {
                val dateTextView = view.findViewById<TextView>(Utils.getID("date", "id"))
                bindRevokedMessageUI(fMessage, dateTextView, "antirevoke", view)
            }
        })

        unknownStatusPlaybackMethod.hook {
            after {
                val obj = ReflectionUtils.getArg(args, method.declaringClass, 0)
                val fMessage = findObjectFMessage(this)
                val field =
                    ReflectionUtils.getFieldByType(method.declaringClass, statusPlaybackClass)

                if (obj == null || field == null || fMessage == null) {
                    logDebug("Invalid parameters")
                    return@after
                }

                val objView = field.get(obj) ?: return@after
                val textViews =
                    ReflectionUtils.getFieldsByType(statusPlaybackClass, TextView::class.java)

                if (textViews.isEmpty()) {
                    logDebug("No text views found")
                    return@after
                }

                val dateId = Utils.getID("date", "id")
                for (textViewField in textViews) {
                    val textView = textViewField.get(objView) as? TextView
                    if (textView != null && textView.id == dateId) {
                        bindRevokedMessageUI(fMessage, textView, "antirevokestatus")
                        break
                    }
                }
            }
        }
    }

    private fun revokeTargetId(revoke: Any): String? {
        var cls: Class<*>? = revoke.javaClass
        while (cls != null && cls != FMessageWpp.TYPE) {
            val field = cls.declaredFields.firstOrNull {
                it.type == String::class.java && !Modifier.isStatic(it.modifiers)
            }
            if (field != null) {
                field.isAccessible = true
                return field.get(revoke) as String?
            }
            cls = cls.superclass
        }
        return null
    }

    private fun bindRevokedMessageUI(
        fMessage: FMessageWpp,
        dateTextView: TextView?,
        antirevokeType: String,
        boundView: View? = null
    ) {
        if (dateTextView == null) return
        val antirevokeValue = xprefs.getString(antirevokeType, "0")?.toIntOrNull() ?: 0
        if (antirevokeValue == 0) return

        val key = fMessage.key
        val boundMessageId = key.messageID

        resetRevokedDecoration(dateTextView)
        ReflectionUtils.setAdditionalInstanceField(
            dateTextView,
            FIELD_BOUND_MESSAGE_ID,
            boundMessageId
        )

        val chatKey = key.remoteJid.chatKey ?: return
        val rowId = fMessage.rowId
        val messageRevokedList = getRevokedMessagesForJid(fMessage)
        val cachedMessageId = if (messageRevokedList.contains(boundMessageId)) {
            boundMessageId
        } else {
            originalMessageKeyCache[rowId]?.takeIf { messageRevokedList.contains(it) }
        }

        if (cachedMessageId != null) {
            val cachedTimestamp = revokedTimestampCache[cachedMessageId]
            if (cachedTimestamp != null) {
                applyRevokedMessageUI(
                    dateTextView,
                    boundView,
                    boundMessageId,
                    antirevokeValue,
                    formatRevokedDate(cachedTimestamp)
                )
                return
            }
        } else if (loadedRevokedJids.contains(chatKey) && isOriginalKeyLookupFresh(rowId)) {
            return
        }

        Utils.databaseExecutor.execute {
            try {
                loadRevokedMessagesForJid(fMessage)
                val messageId = when {
                    messageRevokedList.contains(boundMessageId) -> boundMessageId
                    else -> lookupOriginalMessageKey(rowId)?.takeIf {
                        messageRevokedList.contains(it)
                    }
                } ?: return@execute

                val timestamp = revokedTimestampCache[messageId] ?: run {
                    val loadedTimestamp = DelMessageStore.getInstance(Utils.application)
                        .getTimestampByMessageId(messageId)
                    if (loadedTimestamp > 0) {
                        revokedTimestampCache[messageId] = loadedTimestamp
                    }
                    loadedTimestamp
                }
                val date = formatRevokedDate(timestamp)

                mainHandler.post {
                    if (!isDateViewBoundTo(dateTextView, boundMessageId)) return@post
                    if (boundView != null && !ConversationItemListener.isViewBoundToMessage(
                            boundView,
                            boundMessageId
                        )
                    ) {
                        return@post
                    }
                    applyRevokedMessageUI(
                        dateTextView,
                        boundView,
                        boundMessageId,
                        antirevokeValue,
                        date
                    )
                }
            } catch (t: Throwable) {
                logDebug(t)
            }
        }
    }

    private fun isDateViewBoundTo(dateTextView: TextView, messageId: String): Boolean {
        return ReflectionUtils.getAdditionalInstanceField(
            dateTextView,
            FIELD_BOUND_MESSAGE_ID
        ) == messageId
    }

    private fun resetRevokedDecoration(dateTextView: TextView) {
        restoreDateText(dateTextView)

        val originalClickable = ReflectionUtils.getAdditionalInstanceField(
            dateTextView,
            FIELD_ORIGINAL_CLICKABLE
        ) as? Boolean
        if (originalClickable != null) {
            dateTextView.paint.isUnderlineText = false
            dateTextView.setOnClickListener(null)
            dateTextView.isClickable = originalClickable
            ReflectionUtils.removeAdditionalInstanceField(dateTextView, FIELD_ORIGINAL_CLICKABLE)
        }

        val deletedDrawable =
            ReflectionUtils.getAdditionalInstanceField(dateTextView, FIELD_DELETED_DRAWABLE)
        if (deletedDrawable != null) {
            val drawables = dateTextView.compoundDrawables
            if (drawables[2] === deletedDrawable) {
                dateTextView.setCompoundDrawables(drawables[0], drawables[1], null, drawables[3])
            }
            ReflectionUtils.removeAdditionalInstanceField(dateTextView, FIELD_DELETED_DRAWABLE)
        }
    }

    private fun restoreDateText(dateTextView: TextView) {
        val originalText = ReflectionUtils.getAdditionalInstanceField(
            dateTextView,
            FIELD_ORIGINAL_DATE_TEXT
        ) as? String
        val decoratedText = ReflectionUtils.getAdditionalInstanceField(
            dateTextView,
            FIELD_DECORATED_DATE_TEXT
        ) as? String
        // WhatsApp rewrites the date when it binds a message, so any other text is already fresh.
        if (originalText != null && dateTextView.text?.toString() == decoratedText) {
            dateTextView.text = originalText
        }
        ReflectionUtils.removeAdditionalInstanceField(dateTextView, FIELD_ORIGINAL_DATE_TEXT)
        ReflectionUtils.removeAdditionalInstanceField(dateTextView, FIELD_DECORATED_DATE_TEXT)
    }

    private fun decorateDateText(dateTextView: TextView) {
        val currentText = dateTextView.text?.toString().orEmpty()
        val decoratedText = ReflectionUtils.getAdditionalInstanceField(
            dateTextView,
            FIELD_DECORATED_DATE_TEXT
        ) as? String
        if (currentText == decoratedText) return

        val newTextData = "${
            UnobfuscatorCache.getInstance().getString("messagedeleted")
        } | $currentText"
        dateTextView.text = newTextData
        ReflectionUtils.setAdditionalInstanceField(
            dateTextView,
            FIELD_ORIGINAL_DATE_TEXT,
            currentText
        )
        ReflectionUtils.setAdditionalInstanceField(
            dateTextView,
            FIELD_DECORATED_DATE_TEXT,
            newTextData
        )
    }

    private fun formatRevokedDate(timestamp: Long): String? {
        return if (timestamp > 0) {
            dateFormatThreadLocal.get()?.format(Date(timestamp))
        } else {
            null
        }
    }

    private fun applyRevokedMessageUI(
        dateTextView: TextView,
        boundView: View?,
        boundMessageId: String,
        antirevokeValue: Int,
        date: String?
    ) {
        if (date != null) {
            if (ReflectionUtils.getAdditionalInstanceField(
                    dateTextView,
                    FIELD_ORIGINAL_CLICKABLE
                ) == null
            ) {
                ReflectionUtils.setAdditionalInstanceField(
                    dateTextView,
                    FIELD_ORIGINAL_CLICKABLE,
                    dateTextView.isClickable
                )
            }
            dateTextView.paint.isUnderlineText = true
            dateTextView.setOnClickListener {
                if (boundView != null && !ConversationItemListener.isViewBoundToMessage(
                        boundView,
                        boundMessageId
                    )
                ) return@setOnClickListener
                val toastMessage =
                    Utils.application.getString(R.string.message_removed_on)
                        .format(date)
                Utils.showToast(toastMessage, Toast.LENGTH_LONG)
            }
        }

        when (antirevokeValue) {
            1 -> decorateDateText(dateTextView)

            else -> {
                val drawable = Utils.application.getDrawable(R.drawable.deleted) ?: return
                drawable.setBounds(0, 0, drawable.intrinsicWidth, drawable.intrinsicHeight)
                val drawables = dateTextView.compoundDrawables
                dateTextView.setCompoundDrawables(drawables[0], drawables[1], drawable, drawables[3])
                dateTextView.compoundDrawablePadding = 5
                ReflectionUtils.setAdditionalInstanceField(
                    dateTextView,
                    FIELD_DELETED_DRAWABLE,
                    drawable
                )
            }
        }
    }

    private fun handleRevocationAttempt(fMessage: FMessageWpp, messageId: String): Int {
        if (alertedRevocations.add(messageId)) {
            try {
                val alertData = captureRevocationAlertData(fMessage)
                Utils.databaseExecutor.execute {
                    try {
                        handleRevocationAlert(alertData)
                    } catch (t: Throwable) {
                        log(t)
                    }
                }
            } catch (e: Exception) {
                log(e)
            }
        }

        val revokeBoolean = xprefs.getString(
            if (fMessage.key.remoteJid.isStatus) "antirevokestatus" else "antirevoke",
            "0"
        )?.toIntOrNull() ?: 0

        if (revokeBoolean == 0) return 0

        ensureRevokedMessagesLoaded(fMessage)
        val messageRevokedList = getRevokedMessagesForJid(fMessage)
        if (messageRevokedList.add(messageId)) {
            missingOriginalKeyCheckedAt.evictAll()
            Utils.databaseExecutor.execute {
                try {
                    persistRevokedMessage(fMessage, messageId)
                    val mConversation = WppCore.getCurrentConversation()
                    if (mConversation != null && fMessage.key.remoteJid.chatKey == WppCore.getCurrentUserJid()?.chatKey) {
                        mConversation.runOnUiThread {
                            ConversationItemListener.notifyDataSetChanged()
                        }
                    }
                } catch (e: Exception) {
                    logDebug(e)
                }
            }
        }
        return revokeBoolean
    }

    private fun captureRevocationAlertData(fMessage: FMessageWpp): RevocationAlertData {
        val remoteJid = fMessage.key.remoteJid
        val userJid = fMessage.userJid
        val deletedAdminUser = if (remoteJid.isGroup && userJid.isNull) {
            ReflectionUtils.getObjectField(fMessage.getObject(), "A00")
        } else {
            null
        }
        return RevocationAlertData(remoteJid, userJid, deletedAdminUser)
    }

    private fun formatRevocationMessage(alertData: RevocationAlertData): String? {
        var jidAuthor = alertData.remoteJid
        var messageSuffix = Utils.application.getString(R.string.deleted_message)

        if (jidAuthor.isStatus) {
            messageSuffix = Utils.application.getString(R.string.deleted_status)
            jidAuthor = alertData.userJid
        }
        val waContact = WaContactWpp.getWaContactFromJid(jidAuthor)

        val name = waContact?.displayName
            ?: jidAuthor.phoneNumber

        return if (jidAuthor.isGroup) {
            var participantJid = alertData.userJid
            if (participantJid.isNull && alertData.deletedAdminUser != null) {
                participantJid = FMessageWpp.UserJid(alertData.deletedAdminUser)
            }
            val participantWaContact = WaContactWpp.getWaContactFromJid(participantJid)

            val participantName = participantWaContact?.displayName
                ?: participantJid.phoneNumber

            Utils.application
                .getString(R.string.deleted_a_message_in_group, participantName, name)
        } else {
            "$name $messageSuffix"
        }
    }

    private fun handleRevocationAlert(alertData: RevocationAlertData) {
        val message = formatRevocationMessage(alertData) ?: return

        val jidAuthor = alertData.remoteJid
        val actualAuthor = if (jidAuthor.isStatus) alertData.userJid else jidAuthor
        val waContact = WaContactWpp.getWaContactFromJid(actualAuthor)

        val name = waContact?.displayName ?: actualAuthor.phoneNumber

        val taskerAction = if (jidAuthor.isStatus) "deleted_status" else "deleted_message"

        if (xprefs.getBoolean("toastdeleted", false)) {
            val source = when {
                jidAuthor.isStatus -> "status"
                jidAuthor.isGroup -> "groups"
                else -> "private"
            }
            val sources = xprefs.getStringSet("toastdeleted_sources", null)
            if (sources == null || source in sources) {
                Utils.showToast(message, Toast.LENGTH_LONG)
            }
        }

        Tasker.sendTaskerEvent(name, jidAuthor.phoneNumber, taskerAction)
    }

    override fun getPluginName(): String = "Anti Revoke"
}

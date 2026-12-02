package com.wmods.wppenhacer.xposed.features.listeners

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.HeaderViewListAdapter
import android.widget.ListAdapter
import android.widget.ListView
import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.yukihookapi.extension.kavaref.hook
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.WppCore
import com.wmods.wppenhacer.xposed.core.components.FMessageWpp
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator
import com.wmods.wppenhacer.xposed.utils.ReflectionUtils
import com.wmods.wppenhacer.xposed.utils.YukiLog
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArraySet

class ConversationItemListener(
    loader: ClassLoader,
    preferences: SharedPreferences
) : Feature(loader, preferences) {

    data class BoundConversationItem(
        val messageId: String,
        val rowId: Long,
        val message: FMessageWpp
    )

    companion object {
        private const val FIELD_BOUND_MESSAGE_ID = "conversation_item_bound_message_id"

        private val conversationListeners = CopyOnWriteArraySet<OnConversationItemListener>()

        private var adapter: WeakReference<ListAdapter>? = null

        private val listItems = WeakHashMap<View, BoundConversationItem>()

        @JvmStatic
        fun unwrapBaseAdapter(adapter: ListAdapter?): BaseAdapter? {
            var cur: Any? = adapter ?: return null
            if (cur is HeaderViewListAdapter) {
                cur = cur.wrappedAdapter
            }
            if (cur is BaseAdapter) {
                return cur
            }
            return cur?.javaClass?.declaredFields?.firstNotNullOfOrNull { field ->
                if (BaseAdapter::class.java.isAssignableFrom(field.type)) {
                    field.isAccessible = true
                    field.get(cur) as? BaseAdapter
                } else null
            }
        }

        @JvmStatic
        fun notifyDataSetChanged() {
            Handler(Looper.getMainLooper()).post {
                val baseAdapter = unwrapBaseAdapter(adapter?.get())
                baseAdapter?.notifyDataSetChanged()
            }
        }

        @JvmStatic
        fun addListener(listener: OnConversationItemListener) {
            conversationListeners += listener
        }

        @JvmStatic
        fun getBoundMessageId(view: View): String? {
            return ReflectionUtils.getAdditionalInstanceField(
                view,
                FIELD_BOUND_MESSAGE_ID
            ) as? String
        }

        @JvmStatic
        fun isViewBoundToMessage(view: View, messageId: String): Boolean {
            return getBoundMessageId(view) == messageId
        }

        @JvmStatic
        fun forEachBoundItem(action: (ViewGroup, FMessageWpp) -> Unit) {
            for ((view, item) in listItems.entries.toList()) {
                val row = view as? ViewGroup ?: continue
                if (!row.isAttachedToWindow) continue
                try {
                    action(row, item.message)
                } catch (e: Throwable) {
                    YukiLog.log(e)
                }
            }
        }

        @JvmStatic
        fun findBoundView(key: FMessageWpp.Key): ViewGroup? {
            return listItems.entries.firstOrNull { (view, item) ->
                view.isAttachedToWindow && item.message.key == key
            }?.key as? ViewGroup
        }

        private fun bindViewToMessage(view: View, fMessage: FMessageWpp): BoundConversationItem {
            val boundItem = BoundConversationItem(
                messageId = fMessage.key.messageID,
                rowId = fMessage.rowId,
                message = fMessage
            )
            ReflectionUtils.setAdditionalInstanceField(
                view,
                FIELD_BOUND_MESSAGE_ID,
                boundItem.messageId
            )
            listItems[view] = boundItem
            return boundItem
        }
    }

    @Throws(Throwable::class)
    override fun doHook() {
        WppCore.addListenerActivity { activity, type ->
            if (activity.javaClass.simpleName == "Conversation" && type == WppCore.ActivityChangeState.ChangeType.DESTROYED) {
                adapter = null
            }
        }

        ListView::class.java.resolve().firstMethod {
            name = "setAdapter"
            superclass()
            parameters(ListAdapter::class.java)
        }.hook {
            before {
                if (WppCore.getCurrentConversation() == null) return@before

                val listView = instance as ListView
                if (listView.id != android.R.id.list) return@before

                var currentAdapter = args[0] as? ListAdapter
                if (currentAdapter is HeaderViewListAdapter) {
                    currentAdapter = currentAdapter.wrappedAdapter
                }
                if (currentAdapter == null) return@before

                adapter = WeakReference(currentAdapter)
            }
        }

        hookAdapterGetView(Unobfuscator.loadBubbleRelativeLayoutClass(classLoader))
        runCatching { hookPartialConversationRowUpdates() }.onFailure { logDebug(it) }
    }

    private fun hookAdapterGetView(bubbleView: Class<*>) {
        Unobfuscator.loadConversationAdapterGetViewMethod(classLoader).hook {
            after {
                val row = result as? ViewGroup ?: return@after
                if (!bubbleView.isInstance(row)) return@after
                val fMessage = getRowMessage(row) ?: return@after
                bindViewToMessage(row, fMessage)
                notifyItemBind(fMessage, row)
            }
        }
    }

    private fun hookPartialConversationRowUpdates() {
        val method = Unobfuscator.loadRefreshConversationMethod(classLoader)
        val updateTypeIndex = method.parameterTypes.indexOfFirst { it == Int::class.javaPrimitiveType }

        method.hook {
            after {
                if (conversationListeners.isEmpty()) return@after
                if (WppCore.getCurrentConversation() == null) return@after

                val row = args[0] as? ViewGroup ?: return@after
                val updatedObj = args[1] ?: return@after
                val updateType = args.getOrNull(updateTypeIndex) as? Int ?: return@after
                val fMessage = getRowMessage(row) ?: return@after
                if (fMessage.key != FMessageWpp(updatedObj).key) return@after

                bindViewToMessage(row, fMessage)
                notifyItemUpdate(fMessage, row, updateType)
            }
        }
    }

    private fun getRowMessage(row: ViewGroup): FMessageWpp? {
        val fMessageObj = ReflectionUtils.callMethod(row, "getFMessage") ?: return null
        return FMessageWpp(fMessageObj)
    }

    private fun notifyItemBind(fMessage: FMessageWpp, viewGroup: ViewGroup) {
        for (listener in conversationListeners) {
            try {
                listener.onItemBind(fMessage, viewGroup)
            } catch (e: Throwable) {
                logDebug(e)
            }
        }
    }

    private fun notifyItemUpdate(fMessage: FMessageWpp, viewGroup: ViewGroup, updateType: Int) {
        for (listener in conversationListeners) {
            try {
                listener.onItemUpdate(fMessage, viewGroup, updateType)
            } catch (e: Throwable) {
                logDebug(e)
            }
        }
    }

    override fun getPluginName(): String {
        return "Conversation Item Listener"
    }

    fun interface OnConversationItemListener {
        fun onItemBind(
            fMessage: FMessageWpp,
            viewGroup: ViewGroup
        )

        fun onItemUpdate(
            fMessage: FMessageWpp,
            viewGroup: ViewGroup,
            updateType: Int
        ) = onItemBind(fMessage, viewGroup)
    }
}

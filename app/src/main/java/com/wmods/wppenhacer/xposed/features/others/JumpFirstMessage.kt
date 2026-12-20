package com.wmods.wppenhacer.xposed.features.others

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.view.ViewStub
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RelativeLayout
import com.wmods.wppenhacer.R
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.FeatureLoader
import com.wmods.wppenhacer.xposed.core.WppCore
import com.wmods.wppenhacer.xposed.core.WppCore.ActivityChangeState
import com.wmods.wppenhacer.xposed.core.WppCore.getCurrentActivity
import com.wmods.wppenhacer.xposed.core.WppCore.getCurrentUserJid
import com.wmods.wppenhacer.xposed.core.db.MessageStore
import com.wmods.wppenhacer.xposed.core.db.MessageStore.Companion.getInstance
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator.findFirstClassUsingName
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator.loadOnCreatedMenuConversation
import com.wmods.wppenhacer.xposed.utils.DesignUtils.getPrimaryTextColor
import com.wmods.wppenhacer.xposed.utils.Utils
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Method
import java.util.WeakHashMap

class JumpFirstMessage(classLoader: ClassLoader, preferences: SharedPreferences) :
    Feature(classLoader, preferences) {

    override fun doHook() {
        val mode = xprefs.getString(
            "jump_first_message_mode",
            if (xprefs.getBoolean("jump_first_message", false)) MODE_MENU else MODE_DISABLED
        )
        if (mode == MODE_DISABLED) return

        runCatching { hookChatListController() }.onFailure { logDebug(it) }

        when (mode) {
            MODE_MENU -> registerMenuButton()
            MODE_SCROLL_BUTTON -> registerScrollButton()
        }
    }

    private fun registerMenuButton() {
        loadOnCreatedMenuConversation(classLoader).hook {
            after {
                try {
                    val menu = args[0] as Menu
                    if (menu.findItem(R.string.jump_first_message) != null) {
                        return@after
                    }
                    val menuItem =
                        menu.add(0, R.string.jump_first_message, 0, R.string.jump_first_message)
                    menuItem.setOnMenuItemClickListener {
                        val activity =
                            getCurrentActivity() ?: return@setOnMenuItemClickListener false
                        jumpToFirstMessage(activity)
                        true
                    }
                } catch (e: Exception) {
                    logDebug(e)
                }
            }
        }
    }

    private fun registerScrollButton() {
        WppCore.addListenerActivity { activity, type ->
            if (activity.javaClass.simpleName != "Conversation" ||
                type != ActivityChangeState.ChangeType.STARTED
            ) {
                return@addListenerActivity
            }
            val scrollBottomId = Utils.getID("scroll_bottom", "id")
            val scrollBottom = activity.findViewById<View>(scrollBottomId)
                ?: return@addListenerActivity
            val parent = scrollBottom.parent as? RelativeLayout ?: return@addListenerActivity
            if (parent.findViewById<View>(R.id.wae_jump_first_button) != null) {
                return@addListenerActivity
            }
            runCatching { addScrollButton(activity, parent, scrollBottom, scrollBottomId) }
                .onFailure { logDebug(it) }
        }
    }

    private fun addScrollButton(
        activity: Activity,
        parent: RelativeLayout,
        scrollBottom: View,
        scrollBottomId: Int,
    ) {
        val button = FrameLayout(activity).apply {
            id = R.id.wae_jump_first_button
            layoutParams = RelativeLayout.LayoutParams(
                scrollBottom.layoutParams as RelativeLayout.LayoutParams
            )
            clipToPadding = false
            clipChildren = false
            visibility = View.INVISIBLE
        }
        val icon = ImageView(activity).apply {
            contentDescription = Utils.getString(R.string.jump_first_message)
            isClickable = true
            isFocusable = true
            setOnClickListener { jumpToFirstMessage(activity) }
        }
        button.addView(icon)
        parent.addView(button, parent.indexOfChild(scrollBottom) + 1)

        var target: View? = null
        parent.viewTreeObserver.addOnPreDrawListener {
            val current = target?.takeIf { it.parent === parent }
                ?: findScrollBottom(parent, scrollBottomId)?.also {
                    target = it
                    copyLook(activity, button, icon, it)
                }
            followScrollBottom(button, current)
            true
        }
    }

    private fun findScrollBottom(parent: ViewGroup, id: Int): View? {
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child.id == id && child !is ViewStub) return child
        }
        return null
    }

    private fun copyLook(activity: Activity, button: View, icon: ImageView, scrollBottom: View) {
        button.setPadding(
            scrollBottom.paddingLeft,
            scrollBottom.paddingTop,
            scrollBottom.paddingRight,
            scrollBottom.paddingBottom
        )
        val drawable =
            FeatureLoader.moduleContext.getDrawable(R.drawable.ic_first_message)?.mutate()
        val original = scrollBottom.findViewById<ImageView>(Utils.getID("scroll_bottom_icon", "id"))
        if (original != null) {
            (original.layoutParams as? FrameLayout.LayoutParams)?.let {
                icon.layoutParams = FrameLayout.LayoutParams(it)
            }
            icon.setPadding(
                original.paddingLeft,
                original.paddingTop,
                original.paddingRight,
                original.paddingBottom
            )
            icon.scaleType = original.scaleType
            icon.elevation = original.elevation
            icon.background = original.background?.constantState?.newDrawable(activity.resources)
            drawable?.setTint(original.imageTintList?.defaultColor ?: getPrimaryTextColor())
        } else {
            drawable?.setTint(getPrimaryTextColor())
        }
        icon.setImageDrawable(drawable)
    }

    private fun followScrollBottom(button: View, scrollBottom: View?) {
        val visibility =
            if (scrollBottom != null && scrollBottom.visibility == View.VISIBLE &&
                scrollBottom.height > 0
            ) View.VISIBLE else View.INVISIBLE
        if (button.visibility != visibility) button.visibility = visibility
        if (scrollBottom == null || visibility != View.VISIBLE) return
        if (button.alpha != scrollBottom.alpha) button.alpha = scrollBottom.alpha
        if (button.scaleX != scrollBottom.scaleX) button.scaleX = scrollBottom.scaleX
        if (button.scaleY != scrollBottom.scaleY) button.scaleY = scrollBottom.scaleY
        if (button.translationX != scrollBottom.translationX) {
            button.translationX = scrollBottom.translationX
        }
        val translationY = scrollBottom.translationY - scrollBottom.height
        if (button.translationY != translationY) button.translationY = translationY
    }

    private fun hookChatListController() {
        val method = Unobfuscator.loadScrollToMessageMethod(classLoader) ?: return
        scrollToMessage = method
        method.declaringClass.declaredConstructors
            .filter { it.parameterTypes.singleOrNull() == Context::class.java }
            .forEach { constructor ->
                constructor.hook {
                    after {
                        val controller = instance ?: return@after
                        val activity = getCurrentActivity() ?: return@after
                        synchronized(controllers) { controllers[activity] = controller }
                    }
                }
            }
    }

    private fun jumpToFirstMessage(activity: Activity) {
        val userJid = getCurrentUserJid()
        if (userJid == null || userJid.isNull) {
            return
        }

        var rawJid = userJid.phoneRawString
        if (rawJid.isNullOrEmpty()) {
            rawJid = userJid.userRawString
        }
        if (rawJid.isNullOrEmpty()) {
            return
        }

        val targetJid: String = rawJid
        Utils.databaseExecutor.execute {
            val firstRows = getInstance().getFirstMessageInfosByChatRawJid(targetJid, FIRST_ROWS)
            val firstMessageInfo = firstRows.firstOrNull() ?: return@execute
            val message = firstRows.firstNotNullOfOrNull { WppCore.getFMessageFromRowId(it.rowId) }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) {
                    return@runOnUiThread
                }
                if (message == null || !scrollInPlace(activity, message)) {
                    reopenAt(activity, targetJid, firstMessageInfo)
                }
            }
        }
    }

    private fun scrollInPlace(activity: Activity, message: Any): Boolean {
        val method = scrollToMessage ?: return false
        val controller = synchronized(controllers) { controllers[activity] } ?: return false
        return runCatching { method.invoke(controller, message) }
            .onFailure { logDebug(it) }
            .isSuccess
    }

    private fun reopenAt(activity: Activity, jid: String, info: MessageStore.MessageInfo) {
        try {
            val conversationClass =
                findFirstClassUsingName(classLoader, StringMatchType.EndsWith, "Conversation")
            val intent = Intent(activity, conversationClass)
            intent.putExtra("jid", jid)
            intent.putExtra("sort_id", info.sortId)
            intent.putExtra("row_id", info.rowId)
            intent.putExtra("start_t", SystemClock.uptimeMillis())
            intent.putExtra("mat_entry_point", 64)
            intent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
            activity.startActivity(intent)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
            } else {
                @Suppress("DEPRECATION")
                activity.overridePendingTransition(0, 0)
            }
        } catch (e: Exception) {
            logDebug(e)
        }
    }

    override fun getPluginName(): String {
        return "Jump First Message"
    }

    companion object {
        private const val MODE_DISABLED = "disabled"
        private const val MODE_MENU = "menu"
        private const val MODE_SCROLL_BUTTON = "scroll_button"
        private const val FIRST_ROWS = 20

        @Volatile
        private var scrollToMessage: Method? = null

        private val controllers = WeakHashMap<Activity, Any>()
    }
}

package com.wmods.wppenhacer.xposed.features.general

import android.content.SharedPreferences
import android.view.ViewGroup
import android.widget.ImageView
import com.wmods.wppenhacer.R
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.components.FMessageWpp
import com.wmods.wppenhacer.xposed.core.db.MessageHistoryStore
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator
import com.wmods.wppenhacer.xposed.features.listeners.ConversationItemListener
import com.wmods.wppenhacer.xposed.utils.ReflectionUtils
import com.wmods.wppenhacer.xposed.utils.Utils
import java.lang.reflect.Modifier

class CaptureDevice(classLoader: ClassLoader, xprefs: SharedPreferences) : Feature(
    classLoader,
    xprefs,
) {

    enum class DeviceType(val value: Int) {
        PHONE(0),
        LINKED_DEVICE(1);

        companion object {
            fun fromInt(value: Int): DeviceType {
                return if (value == PHONE.value) PHONE else LINKED_DEVICE
            }
        }
    }

    override fun doHook() {
        if (!xprefs.getBoolean("capture_device", false)) return

        val handlePlaintextMethod =
            Unobfuscator.loadSharedMessageProcessorHandlePlaintextMethod(classLoader)
        handlePlaintextMethod.hook {
            after {
                try {
                    captureDeviceInfo(findProcessedMessage(args.firstOrNull(), instanceOrNull))
                } catch (t: Throwable) {
                    logDebug(t)
                }
            }
        }

        ConversationItemListener.addListener(
            object : ConversationItemListener.OnConversationItemListener {
                override fun onItemBind(fMessage: FMessageWpp, view: ViewGroup) {
                    updateDeviceIndicator(fMessage, view)
                }
            }
        )
    }

    private fun findProcessedMessage(firstArg: Any?, processor: Any?): FMessageWpp? {
        firstArg?.let { findFMessage(it) }?.let { return it }
        if (processor == null) return null
        return processor.javaClass.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }
            .firstNotNullOfOrNull { field ->
                field.isAccessible = true
                field.get(processor)?.let { findFMessage(it) }
            }
    }

    private fun captureDeviceInfo(fMessage: FMessageWpp?) {
        if (fMessage == null) return
        val deviceJid = fMessage.deviceJid ?: return
        val device = (ReflectionUtils.callMethod(deviceJid, "getDevice") as? Number)?.toInt()
            ?: return
        val userjid = fMessage.key.remoteJid.userRawString ?: return
        val messageId = fMessage.key.messageID
        if (messageId.isEmpty()) return

        val deviceType = if (device == DeviceType.PHONE.value) {
            DeviceType.PHONE
        } else {
            DeviceType.LINKED_DEVICE
        }

        MessageHistoryStore.getInstance().insertDeviceInfoAsync(
            userjid = userjid,
            messageId = messageId,
            deviceType = deviceType.value
        )
    }

    private fun findFMessage(firstArg: Any): FMessageWpp? {
        if (FMessageWpp.TYPE.isInstance(firstArg)) {
            return FMessageWpp(firstArg)
        }

        var currentClass: Class<*>? = firstArg.javaClass
        while (currentClass != null) {
            val field = ReflectionUtils.getDeclaredFieldsByExtendType(
                currentClass, FMessageWpp.TYPE
            ).firstOrNull()
            if (field != null) {
                return field.get(firstArg)?.let { FMessageWpp(it) }
            }
            currentClass = currentClass.superclass
        }
        return null
    }

    private fun updateDeviceIndicator(fMessage: FMessageWpp, view: ViewGroup) {
        val deviceIndicator = view.findViewWithTag<ImageView>(DEVICE_TYPE_TAG)
        val messageId = fMessage.key.messageID
        val userjid = fMessage.key.remoteJid.userRawString
        val deviceTypeValue = MessageHistoryStore.getInstance().getDeviceType(
            userjid,
            messageId
        ) {
            ConversationItemListener.notifyDataSetChanged()
        }

        if (deviceTypeValue == null) {
            removeDeviceIndicator(deviceIndicator)
            return
        }

        val dateWrapper = view.findViewById<ViewGroup>(Utils.getID("date_wrapper", "id"))
        if (dateWrapper == null) {
            removeDeviceIndicator(deviceIndicator)
            return
        }

        val target = deviceIndicator ?: ImageView(dateWrapper.context).apply {
            tag = DEVICE_TYPE_TAG
        }
        if (target.parent !== dateWrapper) {
            (target.parent as? ViewGroup)?.removeView(target)
            dateWrapper.addView(target, 0)
        }

        target.setImageResource(
            if (DeviceType.fromInt(deviceTypeValue) == DeviceType.PHONE) {
                R.drawable.device
            } else {
                R.drawable.linked_device
            }
        )
    }

    private fun removeDeviceIndicator(indicator: ImageView?) {
        (indicator?.parent as? ViewGroup)?.removeView(indicator)
    }

    override fun getPluginName(): String = "Capture Device"

    companion object {
        private const val DEVICE_TYPE_TAG = "device_type_text_view"
    }
}

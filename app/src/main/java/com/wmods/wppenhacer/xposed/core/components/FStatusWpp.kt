package com.wmods.wppenhacer.xposed.core.components

import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.yukihookapi.extension.kavaref.hookAll
import com.highcapable.yukihookapi.hook.param.PackageParam
import com.wmods.wppenhacer.xposed.core.WppCore
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator
import com.wmods.wppenhacer.xposed.utils.ReflectionUtils
import com.wmods.wppenhacer.xposed.utils.YukiLog
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

class FStatusWpp(val fstatus: Any?) {

    companion object {

        private lateinit var classFMediaStatus: Class<*>
        private lateinit var methodGetStatusByKey: Method

        lateinit var TYPE: Class<*>
        private lateinit var fieldFStatusKey: Field

        private var mStatusStore: Any? = null

        @JvmStatic
        fun initialize(packageParam: PackageParam, classLoader: ClassLoader) {
            packageParam.apply {
                FStatusKey.initialize(classLoader)
                TYPE = Unobfuscator.loadFStatusClass(classLoader)
                val fStatusKeyClass = Unobfuscator.loadFStatusKeyClass(classLoader)
                fieldFStatusKey = ReflectionUtils.getFieldByType(TYPE, fStatusKeyClass)!!
                methodGetStatusByKey = Unobfuscator.loadGetStatusByKey(classLoader)
                methodGetStatusByKey.declaringClass.resolve().constructor { }.hookAll {
                    after {
                        mStatusStore = instance
                    }
                }
                classFMediaStatus = Unobfuscator.loadFMediaStatusClass(classLoader)
            }
        }

        @JvmStatic
        fun getFStatusFromFKeyStatus(fStatusKey: FStatusKey): FStatusWpp? {
            try {
                if (mStatusStore == null) {
                    mStatusStore = methodGetStatusByKey.declaringClass.declaredConstructors.first()
                        .newInstance()
                }
                val fStatus = methodGetStatusByKey.invoke(mStatusStore, fStatusKey.thisObject)
                    ?: return null
                return FStatusWpp(fStatus)
            } catch (e: Exception) {
                YukiLog.log(e)
            }
            return null
        }

    }


    init {
        if (fstatus == null) throw RuntimeException("Object FStatus is null")
        if (!TYPE.isInstance(fstatus))
            throw RuntimeException("Object is not a FStatus Instance")
    }

    val isMediaFile by lazy {
        classFMediaStatus.isInstance(fstatus)
    }


    val fStatusKey by lazy {
        FStatusKey(fieldFStatusKey.get(fstatus))
    }


    val fMessage: FMessageWpp? by lazy {
        try {
            FMessageWpp(WppCore.getFMessageFromFStatus(fstatus))
        } catch (e: Exception) {
            YukiLog.log(e)
            null
        }
    }

    private val mediaFileAccessor: Pair<(Any) -> Any?, Method>? by lazy {
        val fromField = classFMediaStatus.declaredFields.firstNotNullOfOrNull { field ->
            findFileMethod(field.type)?.let { method ->
                field.isAccessible = true
                Pair<(Any) -> Any?, Method>({ field.get(it) }, method)
            }
        }
        fromField ?: classFMediaStatus.declaredMethods.firstNotNullOfOrNull { getter ->
            if (getter.parameterCount != 0 || Modifier.isStatic(getter.modifiers)) {
                return@firstNotNullOfOrNull null
            }
            findFileMethod(getter.returnType)?.let { method ->
                getter.isAccessible = true
                Pair<(Any) -> Any?, Method>({ getter.invoke(it) }, method)
            }
        }
    }

    private fun findFileMethod(type: Class<*>): Method? {
        if (type.isPrimitive || type.isArray) return null
        return type.declaredMethods.firstOrNull {
            it.returnType == File::class.java && it.parameterCount == 0 &&
                    !Modifier.isStatic(it.modifiers)
        }?.apply { isAccessible = true }
    }

    fun getMediaData(): Any? {
        if (!isMediaFile) return null
        val (mediaData, _) = mediaFileAccessor ?: run {
            YukiLog.log("Media file accessor not found for FStatus class: ${classFMediaStatus.name}")
            return null
        }
        return runCatching { mediaData(fstatus!!) }.getOrNull()
    }

    fun getMediaFile(): File? {
        val item = getMediaData() ?: return null
        val method = mediaFileAccessor?.second ?: return null
        return runCatching { method.invoke(item) as? File }.getOrNull()
    }

    override fun toString(): String {
        return "FStatusWpp(fstatus=$fstatus, isMedia=$isMediaFile, fStatusKey=$fStatusKey)"
    }

    class FStatusKey {

        companion object {
            /**
             * The class type of the key object.
             */
            lateinit var TYPE: Class<*>

            @JvmStatic
            fun initialize(classLoader: ClassLoader) {
                TYPE = Unobfuscator.loadFStatusKeyClass(classLoader)
            }

        }

        @JvmField
        var senderJid: FMessageWpp.UserJid

        /**
         * The underlying key object from WhatsApp's code.
         */
        @JvmField
        var thisObject: Any? = null

        /**
         * The unique identifier for the message.
         */
        @JvmField
        var messageID: String

        /**
         * A boolean indicating if the message was sent by the current user.
         */
        @JvmField
        var isFromMe: Boolean = false

        /**
         * The JID of whatsapp
         */
        @JvmField
        var remoteJid: FMessageWpp.UserJid


        @JvmField
        var fStatus: FStatusWpp? = null


        val key: FMessageWpp.Key by lazy {
            try {
                ReflectionUtils.findFieldUsingFilter(TYPE) {
                    FMessageWpp.Key.TYPE.isAssignableFrom(it.type)
                }.let {
                    FMessageWpp.Key(it.get(thisObject))
                }
            } catch (e: Exception) {
                YukiLog.log(e)
                FMessageWpp.Key(null)
            }
        }

        constructor(key: Any?) {
            this.thisObject = key
            this.senderJid = FMessageWpp.UserJid(ReflectionUtils.getObjectField(key, "A01"))
            this.messageID = ReflectionUtils.getObjectField(key, "A02") as String
            this.isFromMe = ReflectionUtils.getBooleanField(key, "A03")
            this.remoteJid = FMessageWpp.UserJid(ReflectionUtils.getObjectField(key, "A00"))
            this.fStatus = getFStatusFromFKeyStatus(this)
        }

        override fun toString(): String {
            return "FStatusKey{" +
                    "thisObject=" + thisObject +
                    ", messageID='" + messageID + '\'' +
                    ", isFromMe=" + isFromMe +
                    ", remoteJid=" + remoteJid +
                    ", senderJid=" + senderJid +
                    '}'
        }
    }

}
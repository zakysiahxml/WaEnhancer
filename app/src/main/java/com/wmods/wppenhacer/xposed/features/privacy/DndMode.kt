package com.wmods.wppenhacer.xposed.features.privacy

import android.content.SharedPreferences
import com.highcapable.yukihookapi.hook.param.HookParam
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.WppCore.getPrivBoolean
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator.getMethodDescriptor
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator.loadCallingIncomingPushMethod
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator.loadDndModeMethod

class DndMode(loader: ClassLoader, preferences: SharedPreferences) : Feature(loader, preferences) {

    override fun doHook() {
        if (!getPrivBoolean("dndmode", false)) return
        loadDndModeMethod(classLoader).hook().intercept()
        loadCallingIncomingPushMethod(classLoader)?.hook()?.intercept()
    }

    override fun getPluginName(): String {
        return "Dnd Mode"
    }
}

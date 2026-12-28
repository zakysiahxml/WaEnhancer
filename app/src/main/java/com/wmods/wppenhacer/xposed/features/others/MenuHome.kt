package com.wmods.wppenhacer.xposed.features.others

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.view.Menu
import android.view.MenuItem
import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.yukihookapi.extension.kavaref.hook
import com.wmods.wppenhacer.BuildConfig
import com.wmods.wppenhacer.R
import com.wmods.wppenhacer.utils.HomeButton
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.WppCore.getPrivBoolean
import com.wmods.wppenhacer.xposed.core.WppCore.homeActivityClass
import com.wmods.wppenhacer.xposed.core.WppCore.setPrivBoolean
import com.wmods.wppenhacer.xposed.core.components.AlertDialogWpp
import com.wmods.wppenhacer.xposed.utils.DesignUtils
import com.wmods.wppenhacer.xposed.utils.Utils
import java.util.concurrent.ConcurrentHashMap

class MenuHome(classLoader: ClassLoader, preferences: SharedPreferences) :
    Feature(classLoader, preferences) {
    @Throws(Throwable::class)
    override fun doHook() {
        hookMenu()
        addMenuItem(HomeButton.RESTART, ::insertRestartButton)
        addMenuItem(HomeButton.DND, ::insertDNDOption)
        addMenuItem(HomeButton.GHOST, ::insertGhostModeOption)
        addMenuItem(HomeButton.FREEZE_LAST_SEEN, ::insertFreezeLastSeenOption)
        addMenuItem(HomeButton.OPEN_WAE, ::insertOpenWae)
    }

    private fun insertOpenWae(menu: Menu, activity: Activity): MenuItem? {
        val waeMenu = xprefs.getBoolean("open_wae", true)
        if (!waeMenu) return null
        val order = if (xprefs.getString(HomeButton.PREF_LAYOUT, null) == null) 9999 else 0
        val itemMenu = menu.add(0, 0, order, " " + activity.getString(R.string.app_name))
        val iconDraw = DesignUtils.getDrawableByName("ic_settings")
        itemMenu.icon = iconDraw
        itemMenu.setOnMenuItemClickListener {
            try {
                val intent = activity.packageManager.getLaunchIntentForPackage(
                    BuildConfig.APPLICATION_ID
                )
                intent!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                activity.startActivity(intent)
            } catch (e: Exception) {
                Utils.showToast(e.message)
            }
            true
        }
        return itemMenu
    }

    private fun insertGhostModeOption(menu: Menu, activity: Activity): MenuItem? {
        val ghostmode = getPrivBoolean("ghostmode", false)
        if (!xprefs.getBoolean("ghostmode", true)) {
            if (ghostmode) {
                setPrivBoolean("ghostmode", false)
                Utils.doRestart(activity)
            }
            return null
        }
        val itemMenu = menu.add(0, 0, 0, R.string.ghost_mode)

        val iconDraw =
            activity.getDrawable(if (ghostmode) R.drawable.ghost_enabled else R.drawable.ghost_disabled)
        if (iconDraw != null) {
            itemMenu.icon = iconDraw
        }
        itemMenu.setOnMenuItemClickListener {
            AlertDialogWpp(activity).setTitle(
                activity.getString(
                    R.string.ghost_mode_s,
                    (if (ghostmode) "ON" else "OFF")
                )
            ).setMessage(activity.getString(R.string.ghost_mode_message))
                .setPositiveButton(activity.getString(R.string.disable)) { _, _ ->
                    setPrivBoolean("ghostmode", false)
                    Utils.doRestart(activity)
                }
                .setNegativeButton(activity.getString(R.string.enable)) { _, _ ->
                    setPrivBoolean("ghostmode", true)
                    Utils.doRestart(activity)
                }.show()
            true
        }
        return itemMenu
    }

    private fun insertRestartButton(menu: Menu, activity: Activity): MenuItem? {
        if (!xprefs.getBoolean("restartbutton", true)) return null
        val iconDraw = activity.getDrawable(R.drawable.refresh)
        val itemMenu = menu.add(0, 0, 0, R.string.restart_whatsapp).setIcon(iconDraw)
        itemMenu.setOnMenuItemClickListener {
            Utils.doRestart(activity)
            true
        }
        return itemMenu
    }

    @SuppressLint("DiscouragedApi", "UseCompatLoadingForDrawables", "ApplySharedPref")
    private fun insertDNDOption(menu: Menu, activity: Activity): MenuItem? {
        val dndmode = getPrivBoolean("dndmode", false)
        if (!xprefs.getBoolean("show_dndmode", false)) {
            if (getPrivBoolean("dndmode", false)) {
                setPrivBoolean("dndmode", false)
                Utils.doRestart(activity)
            }
            return null
        }
        val item = menu.add(0, 0, 0, activity.getString(R.string.dnd_mode_title))
        val drawable = Utils.application
            .getDrawable(if (dndmode) R.drawable.airplane_enabled else R.drawable.airplane_disabled)
        if (drawable != null) {
            item.icon = drawable
        }
        item.setOnMenuItemClickListener {
            if (!dndmode) {
                AlertDialogWpp(activity)
                    .setTitle(activity.getString(R.string.dnd_mode_title))
                    .setMessage(activity.getString(R.string.dnd_message))
                    .setPositiveButton(activity.getString(R.string.activate)) { _, _ ->
                        setPrivBoolean("dndmode", true)
                        Utils.doRestart(activity)
                    }
                    .setNegativeButton(activity.getString(R.string.cancel)) { dialog, _ -> dialog?.dismiss() }
                    .create().show()
                return@setOnMenuItemClickListener true
            }
            setPrivBoolean("dndmode", false)
            Utils.doRestart(activity)
            true
        }
        return item
    }

    private fun insertFreezeLastSeenOption(menu: Menu, activity: Activity): MenuItem? {
        val freezelastseen = getPrivBoolean("freezelastseen", false)
        if (!xprefs.getBoolean("show_freezeLastSeen", true)) {
            if (freezelastseen) {
                setPrivBoolean("freezelastseen", false)
                Utils.doRestart(activity)
            }
            return null
        }

        val item = menu.add(0, 0, 0, activity.getString(R.string.freezelastseen_title))
        val drawable = Utils.application
            .getDrawable(if (freezelastseen) R.drawable.eye_disabled else R.drawable.eye_enabled)
        if (drawable != null) {
            item.icon = drawable
        }
        item.setOnMenuItemClickListener {
            if (!freezelastseen) {
                AlertDialogWpp(activity)
                    .setTitle(activity.getString(R.string.freezelastseen_title))
                    .setMessage(activity.getString(R.string.freezelastseen_message))
                    .setPositiveButton(activity.getString(R.string.activate)) { _, _ ->
                        setPrivBoolean("freezelastseen", true)
                        Utils.doRestart(activity)
                    }
                    .setNegativeButton(activity.getString(R.string.cancel)) { dialog, _ -> dialog?.dismiss() }
                    .create().show()
                return@setOnMenuItemClickListener true
            }
            setPrivBoolean("freezelastseen", false)
            Utils.doRestart(activity)
            true
        }
        return item
    }

    private fun hookMenu() {
        homeActivityClass.resolve().firstMethod {
            name = "onCreateOptionsMenu"
            superclass()
            parameters(Menu::class.java)
        }.hook {
            after {
                val menu = args[0] as Menu
                val activity = instance as Activity
                for ((button, onToolbar) in HomeButton.readLayout(xprefs)) {
                    val item = menuItems[button]?.addMenu(menu, activity) ?: continue
                    item.icon?.setTint(
                        if (onToolbar) DesignUtils.getPrimaryTextColor() else -0x796960
                    )
                    if (onToolbar) item.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                }
            }
        }
    }

    override fun getPluginName(): String {
        return "Menu Home"
    }

    fun interface HomeMenuItem {
        fun addMenu(menu: Menu, activity: Activity): MenuItem?
    }

    companion object {
        private val menuItems = ConcurrentHashMap<HomeButton, HomeMenuItem>()

        @JvmStatic
        fun addMenuItem(button: HomeButton, homeMenuItem: HomeMenuItem) {
            menuItems[button] = homeMenuItem
        }
    }
}

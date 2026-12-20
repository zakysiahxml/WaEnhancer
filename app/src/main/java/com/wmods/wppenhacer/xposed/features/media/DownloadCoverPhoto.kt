package com.wmods.wppenhacer.xposed.features.media

import android.annotation.SuppressLint
import android.app.Activity
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.webkit.MimeTypeMap
import android.widget.ImageView
import android.widget.Toast
import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.yukihookapi.extension.kavaref.hook
import com.wmods.wppenhacer.R
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.WppCore
import com.wmods.wppenhacer.xposed.core.components.AlertDialogWpp
import com.wmods.wppenhacer.xposed.core.components.FMessageWpp.UserJid
import com.wmods.wppenhacer.xposed.core.components.WaContactWpp
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator
import com.wmods.wppenhacer.xposed.utils.ReflectionUtils
import com.wmods.wppenhacer.xposed.utils.Utils
import org.luckypray.dexkit.query.enums.StringMatchType
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.lang.reflect.Method
import java.net.HttpURLConnection
import java.net.URL
import androidx.core.graphics.createBitmap

class DownloadCoverPhoto(classLoader: ClassLoader, preferences: SharedPreferences) :
    Feature(classLoader, preferences) {

    private class DownloadedImage(val bytes: ByteArray, val extension: String)

    override fun doHook() {
        val coverFileMethod = Unobfuscator.loadGetCoverPhotoFileMethod(classLoader) ?: return
        runCatching { hookCoverPhotoScreen(coverFileMethod) }.onFailure { logDebug(it) }
        runCatching { hookContactInfoCover() }.onFailure { logDebug(it) }
    }

    private fun hookCoverPhotoScreen(coverFileMethod: Method) {
        val createMethod = Unobfuscator.loadViewCoverPhotoCreateMethod(classLoader) ?: return
        createMethod.declaringClass.resolve().firstMethod {
            name = "onCreateOptionsMenu"
        }.hook {
            after {
                val activity = instance<Activity>()
                val menu = args[0] as Menu
                menu.add(0, 0, 0, R.string.download).apply {
                    setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                    setIcon(R.drawable.download)
                    setOnMenuItemClickListener {
                        Utils.executor.execute { saveCoverFile(activity, coverFileMethod) }
                        true
                    }
                }
            }
        }
    }

    private fun hookContactInfoCover() {
        val contactInfoClass = Unobfuscator.findFirstClassUsingName(
            classLoader,
            StringMatchType.EndsWith,
            ".ContactInfoActivity"
        )
        val userJidClass = Unobfuscator.findFirstClassUsingName(
            classLoader,
            StringMatchType.EndsWith,
            "jid.UserJid"
        )
        val jidMethod = ReflectionUtils.findMethodUsingFilter(contactInfoClass) {
            it.parameterCount == 0 && userJidClass.isAssignableFrom(it.returnType)
        }
        val coverId = Utils.getID("picture", "id")
        if (coverId <= 0) return
        WppCore.addListenerActivity { activity, changeType ->
            if (changeType != WppCore.ActivityChangeState.ChangeType.STARTED) return@addListenerActivity
            if (!contactInfoClass.isInstance(activity)) return@addListenerActivity
            val cover = activity.findViewById<ImageView>(coverId) ?: return@addListenerActivity
            watchCoverTaps(activity, cover, jidMethod)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun watchCoverTaps(activity: Activity, cover: ImageView, jidMethod: Method) {
        val detector = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            @SuppressLint("ThreadConstraint")
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                askDownload(activity, cover, jidMethod)
                return true
            }
        })
        cover.setOnTouchListener { _, event ->
            val ours = !cover.hasOnClickListeners() && cover.drawable != null &&
                    cover.visibility == View.VISIBLE
            ours && detector.onTouchEvent(event)
        }
    }

    @SuppressLint("ThreadConstraint")
    private fun askDownload(activity: Activity, cover: ImageView, jidMethod: Method) {
        val userJid = runCatching {
            ReflectionUtils.callMethod(jidMethod, activity)?.let { UserJid(it) }
        }.getOrNull() ?: return
        val shown = runCatching { cover.drawable?.toJpeg() }
            .onFailure { logDebug(it) }.getOrNull() ?: return
        AlertDialogWpp(activity)
            .setMessage(Utils.getString(R.string.download_cover_photo_question))
            .setPositiveButton(Utils.getString(R.string.download)) { _, _ ->
                Utils.executor.execute { saveContactInfoCover(userJid, shown) }
            }
            .setNegativeButton(Utils.getString(R.string.cancel), null)
            .show()
    }

    private fun saveContactInfoCover(userJid: UserJid, shown: ByteArray) {
        val original = businessCoverUrl(userJid)?.let(::download)
        if (original != null) {
            save(userJid, original.bytes.inputStream(), original.extension)
            return
        }
        Utils.showToast(
            Utils.getString(R.string.cover_photo_original_unavailable),
            Toast.LENGTH_SHORT
        )
        save(userJid, shown.inputStream(), "jpg")
    }

    private fun businessCoverUrl(userJid: UserJid): String? {
        val jids = listOfNotNull(userJid.phoneRawString, userJid.userRawString).distinct()
        if (jids.isEmpty()) return null
        val db = WppCore.getWaDatabase() ?: return null
        val placeholders = jids.joinToString(",") { "?" }
        return runCatching {
            db.rawQuery(
                "SELECT cover_photo_url FROM wa_biz_profiles WHERE jid IN ($placeholders) " +
                        "AND cover_photo_url IS NOT NULL AND cover_photo_url != ''",
                jids.toTypedArray()
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        }.onFailure { logDebug(it) }.getOrNull()
    }

    private fun download(url: String): DownloadedImage? = runCatching {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return@runCatching null
            val mimeType = connection.contentType?.substringBefore(';')?.trim()
            val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
                ?.takeIf { mimeType?.startsWith("image/") == true } ?: "jpg"
            DownloadedImage(connection.inputStream.use { it.readBytes() }, extension)
        } finally {
            connection.disconnect()
        }
    }.onFailure { logDebug(it) }.getOrNull()

    private fun saveCoverFile(activity: Activity, coverFileMethod: Method) {
        val result = runCatching {
            val contactObj = fieldValue(activity, WaContactWpp.TYPE) ?: return@runCatching null
            val helper = fieldValue(activity, coverFileMethod.declaringClass)
                ?: return@runCatching null
            val file = ReflectionUtils.callMethod(coverFileMethod, helper, contactObj) as? File
            file?.takeIf { it.exists() }?.let { WaContactWpp(contactObj).userJid to it }
        }.onFailure { logDebug(it) }.getOrNull()
        if (result == null) {
            Utils.showToast(
                Utils.getString(R.string.error_when_saving_try_again),
                Toast.LENGTH_SHORT
            )
            return
        }
        val (userJid, file) = result
        save(userJid, file.inputStream(), "jpg")
    }

    private fun save(userJid: UserJid, input: InputStream, extension: String) {
        val destPath = try {
            Utils.getDestination("Profile Photo")
        } catch (e: Exception) {
            Utils.showToast(e.toString(), Toast.LENGTH_LONG)
            return
        }
        var savedTo = destPath
        val name = "Cover_" + Utils.generateName(userJid, extension)
        val error = Utils.copyFile(input, destPath, name) { savedTo = it }
        if (TextUtils.isEmpty(error)) {
            Utils.showToast(Utils.getString(R.string.saved_to) + savedTo, Toast.LENGTH_LONG)
        } else {
            Utils.showToast(
                Utils.getString(R.string.error_when_saving_try_again) + " " + error,
                Toast.LENGTH_LONG
            )
        }
    }

    private fun fieldValue(activity: Activity, type: Class<*>): Any? {
        val field = ReflectionUtils.getFieldByType(activity.javaClass, type) ?: return null
        return field.get(activity)
    }

    private fun Drawable.toJpeg(): ByteArray? {
        val bitmap = if (this is BitmapDrawable) {
            bitmap
        } else {
            if (intrinsicWidth <= 0 || intrinsicHeight <= 0) return null
            createBitmap(intrinsicWidth, intrinsicHeight).also {
                val oldBounds = copyBounds()
                setBounds(0, 0, intrinsicWidth, intrinsicHeight)
                draw(Canvas(it))
                bounds = oldBounds
            }
        }
        if (bitmap == null || bitmap.isRecycled) return null
        return ByteArrayOutputStream().use {
            bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it)
            it.toByteArray()
        }
    }

    override fun getPluginName(): String = "Download Cover Photo"
}

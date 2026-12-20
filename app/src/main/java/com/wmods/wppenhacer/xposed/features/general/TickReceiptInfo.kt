package com.wmods.wppenhacer.xposed.features.general

import android.content.SharedPreferences
import android.icu.text.MeasureFormat
import android.icu.text.MeasureFormat.FormatWidth
import android.icu.text.RelativeDateTimeFormatter
import android.icu.text.RelativeDateTimeFormatter.AbsoluteUnit
import android.icu.text.RelativeDateTimeFormatter.Direction
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Toast
import com.wmods.wppenhacer.R
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.components.FMessageWpp
import com.wmods.wppenhacer.xposed.core.db.MessageStore
import com.wmods.wppenhacer.xposed.features.listeners.ConversationItemListener
import com.wmods.wppenhacer.xposed.utils.Utils
import java.util.Locale

class TickReceiptInfo(classLoader: ClassLoader, preferences: SharedPreferences) :
    Feature(classLoader, preferences) {

    override fun doHook() {
        if (!xprefs.getBoolean(PREF_KEY, true)) return
        val statusId = Utils.getID("status", "id")
        if (statusId == 0) return

        ConversationItemListener.addListener(object :
            ConversationItemListener.OnConversationItemListener {
            override fun onItemBind(fMessage: FMessageWpp, viewGroup: ViewGroup) {
                val status = viewGroup.findViewById<ImageView?>(statusId) ?: return
                if (!fMessage.key.isFromMe) {
                    status.setOnClickListener(null)
                    status.setOnLongClickListener(null)
                    status.isClickable = false
                    status.isLongClickable = false
                    return
                }
                val rowId = fMessage.rowId
                status.setOnClickListener { showReceipts(rowId) }
                status.setOnLongClickListener { viewGroup.performLongClick() }
            }
        })
    }

    private fun showReceipts(rowId: Long) {
        Utils.executor.execute {
            try {
                val receipts = MessageStore.getInstance().getReceiptsByRowId(rowId)
                Utils.showToast(buildMessage(receipts), Toast.LENGTH_LONG)
            } catch (e: Throwable) {
                logDebug("Failed to read receipts", e)
            }
        }
    }

    private fun buildMessage(receipts: List<MessageStore.ReceiptInfo>): String {
        val lines = ArrayList<String>()
        addLine(lines, R.string.receipt_delivered, receipts.map { it.delivered }, receipts.size)
        addLine(lines, R.string.receipt_read, receipts.map { it.read }, receipts.size)
        addLine(lines, R.string.receipt_played, receipts.map { it.played }, receipts.size)
        if (lines.isEmpty()) return Utils.getString(R.string.receipt_not_available)
        return lines.joinToString("\n")
    }

    private fun addLine(lines: MutableList<String>, labelRes: Int, times: List<Long>, total: Int) {
        val received = times.filter { it > 0 }
        if (received.isEmpty()) return
        var line = Utils.application.getString(labelRes, formatTime(received.max()))
        if (total > 1) line += " (${received.size}/$total)"
        lines += line
    }

    private fun formatTime(timestamp: Long): String {
        val seconds = ((System.currentTimeMillis() - timestamp) / 1000).coerceAtLeast(0)
        if (seconds < 10) {
            return RelativeDateTimeFormatter.getInstance()
                .format(Direction.PLAIN, AbsoluteUnit.NOW)
        }

        val parts = listOf(
            seconds / DAY to MeasureUnit.DAY,
            seconds % DAY / HOUR to MeasureUnit.HOUR,
            seconds % HOUR / MINUTE to MeasureUnit.MINUTE,
            seconds % MINUTE to MeasureUnit.SECOND
        )
        val first = parts.indexOfFirst { it.first > 0 }
        val measures = parts.subList(first, minOf(first + 2, parts.size))
            .filter { it.first > 0 }
            .map { Measure(it.first, it.second) }

        val duration = MeasureFormat.getInstance(Locale.getDefault(), FormatWidth.WIDE)
            .formatMeasures(*measures.toTypedArray())
        return Utils.application.getString(R.string.receipt_time_ago, duration)
    }

    override fun getPluginName(): String = "Tick Receipt Info"

    companion object {
        private const val PREF_KEY = "tick_receipt_info"

        private const val MINUTE = 60L
        private const val HOUR = 60 * MINUTE
        private const val DAY = 24 * HOUR
    }
}

package com.wmods.wppenhacer.preference

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.preference.Preference
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.wmods.wppenhacer.R
import com.wmods.wppenhacer.utils.HomeButton
import java.util.Collections
import androidx.core.content.edit

class HomeButtonsPreference(context: Context, attrs: AttributeSet?) : Preference(context, attrs) {

    override fun onClick() {
        val prefs = sharedPreferences ?: return
        val layout = HomeButton.readLayout(prefs)
        val items = layout.filter { it.button.isEnabled(prefs) }.toMutableList()
        val builder = MaterialAlertDialogBuilder(context).setTitle(title)
        if (items.isEmpty()) {
            builder.setMessage(R.string.home_buttons_empty)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }

        val content = LayoutInflater.from(context).inflate(R.layout.dialog_home_buttons, null)
        val list = content.findViewById<RecyclerView>(R.id.home_buttons_list)
        list.layoutManager = LinearLayoutManager(context)
        val touchHelper = ItemTouchHelper(DragCallback(items))
        list.adapter = ButtonsAdapter(items, touchHelper)
        touchHelper.attachToRecyclerView(list)

        builder.setView(content)
            .setPositiveButton(R.string.save) { _, _ ->
                val reordered = items.iterator()
                persistString(HomeButton.serialize(layout.map {
                    if (it.button.isEnabled(prefs)) reordered.next() else it
                }))
            }
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.custom_privacy_default) { _, _ ->
                prefs.edit { remove(key) }
            }
            .show()
    }

    private class ButtonHolder(view: View) : RecyclerView.ViewHolder(view) {
        val handle: ImageView = view.findViewById(R.id.drag_handle)
        val icon: ImageView = view.findViewById(R.id.button_icon)
        val title: TextView = view.findViewById(R.id.button_title)
        val position: TextView = view.findViewById(R.id.button_position)
        val toggle: MaterialSwitch = view.findViewById(R.id.button_toggle)
    }

    private class ButtonsAdapter(
        private val items: MutableList<HomeButton.Placement>,
        private val touchHelper: ItemTouchHelper
    ) : RecyclerView.Adapter<ButtonHolder>() {

        @SuppressLint("ClickableViewAccessibility")
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ButtonHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_home_button, parent, false)
            val holder = ButtonHolder(view)
            holder.handle.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) touchHelper.startDrag(holder)
                false
            }
            view.setOnClickListener {
                val index = holder.bindingAdapterPosition
                if (index == RecyclerView.NO_POSITION) return@setOnClickListener
                items[index] = items[index].copy(onToolbar = !items[index].onToolbar)
                bindPosition(holder, items[index].onToolbar)
            }
            return holder
        }

        override fun onBindViewHolder(holder: ButtonHolder, position: Int) {
            val item = items[position]
            holder.icon.setImageResource(item.button.icon)
            holder.title.setText(item.button.title)
            bindPosition(holder, item.onToolbar)
        }

        private fun bindPosition(holder: ButtonHolder, onToolbar: Boolean) {
            holder.toggle.isChecked = onToolbar
            holder.position.setText(
                if (onToolbar) R.string.home_buttons_toolbar else R.string.home_buttons_menu
            )
        }

        override fun getItemCount(): Int = items.size
    }

    private class DragCallback(private val items: MutableList<HomeButton.Placement>) :
        ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
            val step = if (from < to) 1 else -1
            var index = from
            while (index != to) {
                Collections.swap(items, index, index + step)
                index += step
            }
            recyclerView.adapter?.notifyItemMoved(from, to)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
    }
}

package com.itzcrynix.cbzconverter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.itzcrynix.cbzconverter.CbzConverter.ConversionException.Reason
import com.itzcrynix.cbzconverter.MainViewModel.Item
import com.itzcrynix.cbzconverter.MainViewModel.Status
import com.itzcrynix.cbzconverter.databinding.ItemResultBinding

class ResultsAdapter(private val onOpen: (CbzConverter.Output) -> Unit) :
    ListAdapter<Item, ResultsAdapter.Holder>(Diff) {

    class Holder(val binding: ItemResultBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(ItemResultBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        val context = holder.itemView.context
        val b = holder.binding
        val output = item.output

        b.title.text = item.sourceName
        b.subtitle.text = when (item.status) {
            Status.WAITING -> context.getString(R.string.status_waiting)
            Status.CONVERTING -> context.getString(R.string.status_converting)
            Status.CANCELLED -> context.getString(R.string.status_cancelled)
            Status.DONE -> {
                val path = listOfNotNull(output?.folder, output?.fileName).joinToString("/")
                context.resources.getQuantityString(
                    R.plurals.status_done, output?.pageCount ?: 0, output?.pageCount ?: 0, path
                )
            }
            Status.FAILED -> context.getString(errorText(item.error))
        }

        val (icon, colorAttr) = when (item.status) {
            Status.DONE -> R.drawable.ic_check_circle to androidx.appcompat.R.attr.colorPrimary
            Status.FAILED -> R.drawable.ic_error to androidx.appcompat.R.attr.colorError
            Status.CONVERTING -> R.drawable.ic_hourglass to androidx.appcompat.R.attr.colorPrimary
            else -> R.drawable.ic_hourglass to com.google.android.material.R.attr.colorOutline
        }
        b.icon.setImageResource(icon)
        b.icon.setColorFilter(MaterialColors.getColor(b.icon, colorAttr))

        val canOpen = item.status == Status.DONE && output != null
        b.root.isClickable = canOpen
        b.root.isFocusable = canOpen
        b.openHint.visibility = if (canOpen) android.view.View.VISIBLE else android.view.View.GONE
        b.root.setOnClickListener(if (canOpen) ({ onOpen(output!!) }) else null)
    }

    private fun errorText(reason: Reason?) = when (reason) {
        Reason.CANNOT_READ -> R.string.error_cannot_read
        Reason.NOT_AN_ARCHIVE -> R.string.error_not_an_archive
        Reason.NO_IMAGES -> R.string.error_no_images
        Reason.BAD_IMAGE -> R.string.error_bad_image
        Reason.CANNOT_WRITE -> R.string.error_cannot_write
        Reason.OUT_OF_MEMORY -> R.string.error_out_of_memory
        null -> R.string.error_unknown
    }

    private object Diff : DiffUtil.ItemCallback<Item>() {
        override fun areItemsTheSame(a: Item, b: Item) = a.id == b.id
        override fun areContentsTheSame(a: Item, b: Item) = a == b
    }
}

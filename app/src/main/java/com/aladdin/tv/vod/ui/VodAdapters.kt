package com.aladdin.tv.vod.ui

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.AsyncListDiffer
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.aladdin.tv.R
import com.aladdin.tv.vod.model.VodEpisode
import com.aladdin.tv.vod.model.VodItem
import com.aladdin.tv.vod.model.VodPlaySource
import com.aladdin.tv.vod.network.VodImageLoader

data class VodChipItem(
    val id: String,
    val label: String,
)

private fun <T> RecyclerView.Adapter<*>.refreshRows(
    before: List<T>, after: List<T>, selectionChanged: (Int, T) -> Boolean
) {
    val shared = minOf(before.size, after.size)
    for (i in 0 until shared) {
        if (before[i] != after[i] || selectionChanged(i, after[i])) notifyItemChanged(i)
    }
    if (before.size > shared) notifyItemRangeRemoved(shared, before.size - shared)
    if (after.size > shared) notifyItemRangeInserted(shared, after.size - shared)
}

class VodNavRailAdapter(
    private val tvLargeMode: Boolean = false,
    private val compactHeight: Boolean = false,
    private val onSelected: (Int, VodChipItem) -> Unit,
) : RecyclerView.Adapter<VodNavRailAdapter.NavViewHolder>() {

    private var items: List<VodChipItem> = emptyList()
    private var selectedIndex: Int = 0

    fun submit(list: List<VodChipItem>, activeIndex: Int = 0) {
        val before = items
        val previous = selectedIndex
        items = list
        selectedIndex = activeIndex.coerceIn(0, (list.size - 1).coerceAtLeast(0))
        refreshRows(before, list) { i, _ -> (i == previous) != (i == selectedIndex) }
    }

    fun setSelectedIndex(index: Int) {
        if (index == selectedIndex || index !in items.indices) return
        val prev = selectedIndex
        selectedIndex = index
        notifyItemChanged(prev)
        notifyItemChanged(index)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): NavViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_vod_nav, parent, false) as TextView
        if (tvLargeMode) {
            val d = parent.resources.displayMetrics.density
            val hDp = if (compactHeight) 32f else 38f
            view.layoutParams = view.layoutParams.apply { height = (hDp * d).toInt() }
            view.textSize = if (compactHeight) 15.5f else 17f
            view.setPadding((10f * d).toInt(), 0, (10f * d).toInt(), 0)
        }
        return NavViewHolder(view)
    }

    override fun onBindViewHolder(holder: NavViewHolder, position: Int) {
        val item = items[position]
        val isSelected = position == selectedIndex
        holder.tv.text = item.label
        holder.tv.isSelected = isSelected
        holder.tv.setTextColor(
            ContextCompat.getColor(
                holder.tv.context,
                if (isSelected) R.color.vod_on_accent else R.color.vod_text_chip,
            )
        )
        holder.tv.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                onSelected(pos, items[pos])
            }
        }
    }

    override fun getItemCount(): Int = items.size

    class NavViewHolder(val tv: TextView) : RecyclerView.ViewHolder(tv)
}

class VodYearRailAdapter(
    private val tvLargeMode: Boolean = false,
    private val compactHeight: Boolean = false,
    private val onSelected: (Int, VodChipItem) -> Unit,
) : RecyclerView.Adapter<VodYearRailAdapter.YearViewHolder>() {

    private var items: List<VodChipItem> = emptyList()
    private var selectedIndex: Int = 0

    fun submit(list: List<VodChipItem>, activeIndex: Int = 0) {
        val before = items
        val previous = selectedIndex
        items = list
        selectedIndex = activeIndex.coerceIn(0, (list.size - 1).coerceAtLeast(0))
        refreshRows(before, list) { i, _ -> (i == previous) != (i == selectedIndex) }
    }

    fun setSelectedIndex(index: Int) {
        if (index == selectedIndex || index !in items.indices) return
        val prev = selectedIndex
        selectedIndex = index
        notifyItemChanged(prev)
        notifyItemChanged(index)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): YearViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_vod_year, parent, false) as TextView
        if (tvLargeMode) {
            val d = parent.resources.displayMetrics.density
            val hDp = if (compactHeight) 29f else 34f
            view.layoutParams = view.layoutParams.apply { height = (hDp * d).toInt() }
            view.textSize = if (compactHeight) 14f else 15.5f
        }
        return YearViewHolder(view)
    }

    override fun onBindViewHolder(holder: YearViewHolder, position: Int) {
        val item = items[position]
        val isSelected = position == selectedIndex
        holder.tv.text = item.label
        holder.tv.isSelected = isSelected
        holder.tv.setTextColor(
            ContextCompat.getColor(
                holder.tv.context,
                if (isSelected) R.color.vod_on_accent else R.color.vod_text_chip,
            )
        )
        holder.tv.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                onSelected(pos, items[pos])
            }
        }
    }

    override fun getItemCount(): Int = items.size

    class YearViewHolder(val tv: TextView) : RecyclerView.ViewHolder(tv)
}

class VodChipAdapter(
    private val tvLargeMode: Boolean = false,
    private val compactWidth: Boolean = false,
    private val onSelected: (Int, VodChipItem) -> Unit,
) : RecyclerView.Adapter<VodChipAdapter.ChipViewHolder>() {

    private var items: List<VodChipItem> = emptyList()
    private var selectedIndex: Int = 0

    fun submit(list: List<VodChipItem>, activeIndex: Int = 0) {
        val before = items
        val previous = selectedIndex
        items = list
        selectedIndex = activeIndex.coerceIn(0, (list.size - 1).coerceAtLeast(0))
        refreshRows(before, list) { i, _ -> (i == previous) != (i == selectedIndex) }
    }

    fun setSelectedIndex(index: Int) {
        if (index == selectedIndex || index !in items.indices) return
        val prev = selectedIndex
        selectedIndex = index
        notifyItemChanged(prev)
        notifyItemChanged(index)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChipViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_vod_chip, parent, false) as TextView
        if (tvLargeMode) {
            val d = parent.resources.displayMetrics.density
            val hDp = if (compactWidth) 32f else 38f
            val pDp = if (compactWidth) 9f else 14f
            val marginEndDp = if (compactWidth) 4f else 6f
            view.layoutParams = (view.layoutParams as ViewGroup.MarginLayoutParams).apply {
                height = (hDp * d).toInt()
                marginEnd = (marginEndDp * d).toInt()
            }
            view.textSize = if (compactWidth) 12.5f else 15f
            view.setPadding((pDp * d).toInt(), 0, (pDp * d).toInt(), 0)
        }
        return ChipViewHolder(view)
    }

    override fun onBindViewHolder(holder: ChipViewHolder, position: Int) {
        val item = items[position]
        val isSelected = position == selectedIndex
        holder.tv.text = item.label
        holder.tv.isSelected = isSelected
        holder.tv.setTextColor(
            ContextCompat.getColor(
                holder.tv.context,
                if (isSelected) R.color.vod_on_accent else R.color.vod_text_chip,
            )
        )
        holder.tv.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                setSelectedIndex(pos)
                onSelected(pos, items[pos])
            }
        }
    }

    override fun getItemCount(): Int = items.size

    class ChipViewHolder(val tv: TextView) : RecyclerView.ViewHolder(tv)
}

class VodPosterAdapter(
    private val imageLoader: VodImageLoader,
    private val tvLargeMode: Boolean = false,
    private val onLongClick: ((VodItem, Int) -> Boolean)? = null,
    private val onClick: (VodItem, Int) -> Unit,
) : RecyclerView.Adapter<VodPosterAdapter.PosterViewHolder>() {

    private val differ = AsyncListDiffer(
        this,
        object : DiffUtil.ItemCallback<VodItem>() {
            override fun areItemsTheSame(oldItem: VodItem, newItem: VodItem): Boolean =
                oldItem.detailUrl == newItem.detailUrl

            override fun areContentsTheSame(oldItem: VodItem, newItem: VodItem): Boolean =
                oldItem == newItem
        },
    )

    var submitted: List<VodItem> = emptyList()
        private set
    private var interactionEnabled: Boolean = true
    private var interactionLockToken: Long = 0L

    /** 跨分類／搜尋切換期間暫停舊卡片點擊，回傳本次鎖定代次；僅相同代次的 commit 可解鎖。 */
    fun lockInteractionUntilCommit(): Long {
        interactionEnabled = false
        return ++interactionLockToken
    }

    fun unlockInteraction(expectedToken: Long) {
        if (expectedToken == interactionLockToken) {
            interactionEnabled = true
        }
    }

    fun isCommittedSameAs(list: List<VodItem>): Boolean =
        differ.currentList == list

    fun submit(list: List<VodItem>, expectedToken: Long? = null, onCommitted: (() -> Unit)? = null) {
        val token = expectedToken ?: ++interactionLockToken
        submitted = list
        differ.submitList(list) {
            if (submitted === list && token == interactionLockToken) {
                interactionEnabled = true
            }
            onCommitted?.invoke()
        }
    }

    fun currentCount(): Int = submitted.size

    fun afterCommit(action: () -> Unit) {
        differ.submitList(submitted) { action() }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PosterViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_vod_card, parent, false)
        val holder = PosterViewHolder(view)
        if (tvLargeMode) {
            holder.tvTitle.textSize = 14f
            holder.tvSiteTag.textSize = 12f
            holder.tvRemark.textSize = 12f
        }
        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            val scale = if (hasFocus) 1.055f else 1.0f
            v.elevation = if (hasFocus) 12f else 0f
            v.animate().scaleX(scale).scaleY(scale).setDuration(110).start()
        }
        holder.itemView.setOnClickListener {
            if (!interactionEnabled) return@setOnClickListener
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION && pos < differ.currentList.size) {
                onClick(differ.currentList[pos], pos)
            }
        }
        if (onLongClick != null) {
            holder.itemView.setOnLongClickListener {
                if (!interactionEnabled) return@setOnLongClickListener true
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION && pos < differ.currentList.size) {
                    onLongClick.invoke(differ.currentList[pos], pos)
                } else {
                    false
                }
            }
        }
        return holder
    }

    override fun onBindViewHolder(holder: PosterViewHolder, position: Int) {
        val item = differ.currentList[position]
        val focused = holder.itemView.hasFocus()
        holder.itemView.animate().cancel()
        holder.itemView.scaleX = if (focused) 1.055f else 1.0f
        holder.itemView.scaleY = if (focused) 1.055f else 1.0f
        holder.itemView.elevation = if (focused) 12f else 0f

        val displayTitle = com.aladdin.tv.vod.model.VodTitle.toTraditionalDisplay(item.title)
        holder.tvTitle.text = displayTitle
        holder.tvSiteTag.visibility = View.GONE

        val remark = com.aladdin.tv.vod.model.VodRules.cardRemark(item)
        holder.tvRemark.visibility = if (remark.isBlank()) View.GONE else View.VISIBLE
        holder.tvRemark.text = remark
        holder.itemView.contentDescription = listOf(displayTitle, remark)
            .filter { it.isNotBlank() }.joinToString("，")

        val fallbackPosters = item.alternateSources
            .filter { it.posterUrl.isNotBlank() && it.posterUrl != item.posterUrl }
            .distinctBy { it.posterUrl }
            .take(2)
            .map { it.posterUrl to (it.site.baseUrl + "/") }
        imageLoader.load(
            imageView = holder.ivPoster,
            url = item.posterUrl,
            referer = item.site.baseUrl + "/",
            fallbackUrls = fallbackPosters,
        )
    }

    override fun onViewRecycled(holder: PosterViewHolder) {
        holder.itemView.animate().cancel()
        imageLoader.load(holder.ivPoster, "")
        super.onViewRecycled(holder)
    }

    override fun getItemCount(): Int = differ.currentList.size

    class PosterViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val posterFrame: View = view.findViewById(R.id.posterFrame)
        val ivPoster: ImageView = view.findViewById(R.id.ivPoster)
        val tvSiteTag: TextView = view.findViewById(R.id.tvSiteTag)
        val tvRemark: TextView = view.findViewById(R.id.tvRemark)
        val tvTitle: TextView = view.findViewById(R.id.tvTitle)

        init {
            posterFrame.outlineProvider = ViewOutlineProvider.BACKGROUND
            posterFrame.clipToOutline = true
        }
    }
}

class VodEpisodeAdapter(
    private val tvLargeMode: Boolean = false,
    private val forceDarkStyle: Boolean = false,
    private val onClick: (VodEpisode) -> Unit,
) : RecyclerView.Adapter<VodEpisodeAdapter.EpisodeViewHolder>() {

    private var episodes: List<VodEpisode> = emptyList()
    private var activePlayUrl: String? = null

    fun focusedEpisode(grid: RecyclerView): VodEpisode? {
        val child = grid.focusedChild ?: return null
        return (grid.getChildViewHolder(child) as? EpisodeViewHolder)?.boundEpisode
    }

    fun indexOfPlayUrl(playUrl: String?): Int {
        if (playUrl.isNullOrBlank()) return -1
        return episodes.indexOfFirst { it.playUrl == playUrl }
    }

    fun submit(list: List<VodEpisode>, activeUrl: String? = null) {
        val before = episodes
        val previous = activePlayUrl
        episodes = list
        activePlayUrl = activeUrl
        refreshRows(before, list) { _, ep -> (ep.playUrl == previous) != (ep.playUrl == activePlayUrl) }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EpisodeViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_vod_episode, parent, false) as TextView
        if (forceDarkStyle) {
            view.setBackgroundResource(R.drawable.bg_vod_player_chip)
        }
        if (tvLargeMode) {
            val d = parent.resources.displayMetrics.density
            view.layoutParams = view.layoutParams.apply { height = (46f * d).toInt() }
            view.textSize = 15f
        }
        return EpisodeViewHolder(view)
    }

    override fun onBindViewHolder(holder: EpisodeViewHolder, position: Int) {
        val ep = episodes[position]
        holder.boundEpisode = ep
        val isActive = ep.playUrl == activePlayUrl
        holder.tv.text = ep.title
        holder.tv.isSelected = isActive
        holder.tv.setTextColor(
            if (forceDarkStyle) {
                if (isActive) Color.parseColor("#0B0E14") else Color.parseColor("#F5F5F7")
            } else {
                ContextCompat.getColor(
                    holder.tv.context,
                    if (isActive) R.color.vod_on_accent else R.color.vod_text_primary,
                )
            }
        )
        holder.tv.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                onClick(episodes[pos])
            }
        }
    }

    override fun getItemCount(): Int = episodes.size

    class EpisodeViewHolder(val tv: TextView) : RecyclerView.ViewHolder(tv) {
        var boundEpisode: VodEpisode? = null
    }
}

class VodPlaySourceAdapter(
    private val onClick: (Int, VodPlaySource) -> Unit,
) : RecyclerView.Adapter<VodPlaySourceAdapter.SourceViewHolder>() {

    private var sources: List<VodPlaySource> = emptyList()
    private var activeIndex: Int = 0

    fun submit(list: List<VodPlaySource>, activeIdx: Int) {
        val before = sources
        val previous = activeIndex
        sources = list
        activeIndex = activeIdx.coerceIn(0, (list.size - 1).coerceAtLeast(0))
        refreshRows(before, list) { i, _ -> (i == previous) != (i == activeIndex) }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SourceViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_vod_play_source, parent, false)
        return SourceViewHolder(view)
    }

    override fun onBindViewHolder(holder: SourceViewHolder, position: Int) {
        val isActive = position == activeIndex
        holder.itemView.isSelected = isActive
        holder.tvLabel.text = holder.itemView.context.getString(R.string.vod_line_numbered, position + 1)
        holder.tvLabel.setTextColor(if (isActive) Color.parseColor("#0B0E14") else Color.parseColor("#F5F5F7"))
        if (isActive) {
            holder.tvState.visibility = View.VISIBLE
            holder.tvState.setText(R.string.vod_source_active)
            holder.tvState.setTextColor(Color.parseColor("#0B0E14"))
        } else {
            holder.tvState.visibility = View.GONE
        }
        holder.itemView.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                onClick(pos, sources[pos])
            }
        }
    }

    override fun getItemCount(): Int = sources.size

    class SourceViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvLabel: TextView = view.findViewById(R.id.tvSourceLabel)
        val tvState: TextView = view.findViewById(R.id.tvSourceState)
    }
}

package app.organicmaps.settings

import android.content.Context
import android.util.AttributeSet
import android.util.TypedValue
import android.widget.ProgressBar
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import app.organicmaps.R
import com.google.android.material.color.MaterialColors
import kotlin.math.roundToInt

/** One driving habit: its name, a word for it and a bar from calm to wild. */
class HabitPreference(context: Context, attrs: AttributeSet?) : Preference(context, attrs) {
    private var wildness = 0

    init {
        layoutResource = R.layout.preference_driving_habit
        isSelectable = false
        isPersistent = false
    }

    fun show(wildness: Double) {
        this.wildness = wildness.coerceIn(0.0, 100.0).roundToInt()
        summary = context.getString(DrivingNames.wildness(wildness))
        notifyChanged()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.showTitleAsText()
        // Never empty: a calm driver has a bar, too.
        (holder.findViewById(R.id.habit_wildness) as ProgressBar).progress = wildness.coerceAtLeast(4)
    }
}

/** The nickname itself and its line. */
class NicknamePreference(context: Context, attrs: AttributeSet?) : Preference(context, attrs) {
    init {
        isSelectable = false
        isPersistent = false
        isSingleLineTitle = false
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.showTitleAsText().setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
    }
}

/** Rows that cannot be tapped get a title as pale as the summary. */
private fun PreferenceViewHolder.showTitleAsText() = (findViewById(android.R.id.title) as TextView).apply {
    setTextColor(MaterialColors.getColor(this, android.R.attr.textColorPrimary))
}

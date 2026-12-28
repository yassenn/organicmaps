package app.organicmaps.settings

import android.content.Context
import android.util.AttributeSet
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import app.organicmaps.R
import com.google.android.material.progressindicator.LinearProgressIndicator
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
        // Never empty: a calm driver has a bar, too.
        (holder.findViewById(R.id.habit_wildness) as LinearProgressIndicator).progress = wildness.coerceAtLeast(4)
    }
}

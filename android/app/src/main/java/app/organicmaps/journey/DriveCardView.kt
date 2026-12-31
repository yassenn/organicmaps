package app.organicmaps.journey

import android.content.res.Configuration
import android.content.res.Resources
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import app.organicmaps.R
import app.organicmaps.sdk.util.StringUtils
import app.organicmaps.util.UiUtils
import app.scarpirates.fuel.EmergencyNumber
import app.scarpirates.fuel.EmergencyNumbers
import app.scarpirates.fuel.FuelText
import app.scarpirates.journey.CountryRules
import app.scarpirates.journey.DriveCards
import app.scarpirates.trucks.TruckLimits
import kotlin.math.min
import app.scarpirates.journey.R as Words

/** [DriveCards] on the phone's map: under the turn while navigating, above the buttons while driving freely. */
class DriveCardView private constructor(
    private val activity: FragmentActivity,
    private val card: View,
    private val isNavigation: Boolean,
    private val onShownChanged: Runnable,
) {
    private val listener = DriveCards.Listener(::update)
    private val truckListener = TruckLimits.WarningListener { update() }
    private var isStarted = false
    private var isCovered = false
    private var filled: DriveCards.Card? = null

    init {
        card.findViewById<View>(R.id.scar_drive_card_close).setOnClickListener { DriveCards.close() }
        card.findViewById<View>(R.id.scar_drive_card_action).setOnClickListener {
            val parking = DriveCards.card as? DriveCards.Card.Parking ?: return@setOnClickListener
            DriveCards.close()
            StopsAheadSheet.showParking(activity, parking.lat, parking.lon)
        }
    }

    /** The card while it is on the screen. */
    val shown: View? get() = if (UiUtils.isVisible(card)) card else null

    fun start() {
        isStarted = true
        DriveCards.addListener(listener)
        if (isNavigation) TruckLimits.addWarningListener(truckListener)
        update()
    }

    fun stop() {
        isStarted = false
        DriveCards.removeListener(listener)
        if (isNavigation) TruckLimits.removeWarningListener(truckListener)
    }

    /** A warning needs the place. */
    fun setCovered(isCovered: Boolean) {
        if (this.isCovered == isCovered) return
        this.isCovered = isCovered
        update()
    }

    private fun update() {
        val content = DriveCards.card
        val hasPlace = !isNavigation || !DriveCards.isJunctionShown && TruckLimits.currentWarning == null
        val isShown = isStarted && content != null && !isCovered && hasPlace
        if (isShown && content != filled) {
            filled = content
            when (content) {
                is DriveCards.Card.Country -> fill(content)
                is DriveCards.Card.Parking -> fill(content)
                null -> Unit
            }
        }
        val wasShown = shown != null
        UiUtils.showIf(isShown, card)
        if (wasShown != isShown) onShownChanged.run()
    }

    private fun text(id: Int, text: CharSequence) {
        card.findViewById<TextView>(id).text = text
    }

    private fun fill(parking: DriveCards.Card.Parking) {
        val distance = StringUtils.nativeFormatDistance(DriveCards.PARKING_RADIUS_M).toString(activity)
        text(R.id.scar_drive_card_title, activity.getString(Words.string.scar_stops_parking_title))
        text(
            R.id.scar_drive_card_text,
            activity.resources.getQuantityString(Words.plurals.scar_parking_offer, parking.count, parking.count, distance),
        )
        UiUtils.hide(card.findViewById(R.id.scar_drive_card_limits))
        UiUtils.show(card.findViewById(R.id.scar_drive_card_action))
    }

    private fun fill(country: DriveCards.Card.Country) {
        text(R.id.scar_drive_card_title, activity.getString(Words.string.scar_country_title, country.name))
        val rules = CountryRules.countryOf(country.region)?.let(CountryRules::of)
        val lines = ArrayList<String>()
        val limits = card.findViewById<LinearLayout>(R.id.scar_drive_card_limits)
        limits.removeAllViews()
        if (rules != null) {
            rules.town?.let { addLimit(limits, Words.string.scar_country_town, it) }
            addLimit(limits, Words.string.scar_country_road, rules.country)
            rules.motorway?.let { addLimit(limits, Words.string.scar_country_motorway, it) }
            lines += activity.getString(Words.string.scar_country_km_h)
        }
        UiUtils.showIf(rules != null, limits)
        // Only confirmed numbers, and from this phone: another country's would be worse than none.
        if (EmergencyNumbers.isKnown(country.region)) {
            for (number in EmergencyNumbers.forRegion(country.region).single().numbers) {
                // This is a mobile, so nothing has to say which number is for one.
                if (number.line != EmergencyNumber.Line.LANDLINE)
                    lines += "${FuelText.service(activity, number.copy(line = EmergencyNumber.Line.ANY))}: ${number.number}"
            }
        }
        text(R.id.scar_drive_card_text, lines.joinToString("\n"))
        UiUtils.showIf(lines.isNotEmpty(), card.findViewById(R.id.scar_drive_card_text))
        UiUtils.hide(card.findViewById(R.id.scar_drive_card_action))
    }

    private fun addLimit(parent: LinearLayout, @StringRes name: Int, limit: Int) {
        val white = ContextCompat.getColor(activity, R.color.white_primary)
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        column.addView(LimitSign.create(activity, limit))
        column.addView(
            TextView(activity).apply {
                setText(name)
                textSize = 14f
                setTextColor(white)
                gravity = Gravity.CENTER_HORIZONTAL
            },
        )
        parent.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    companion object {
        /** @param bottomMargin of the cards in free driving */
        @JvmStatic
        fun create(activity: FragmentActivity, frame: View, bottomMargin: Int, onShownChanged: Runnable): DriveCardView? {
            if (frame !is ViewGroup) return null
            val res = frame.resources
            val card = LayoutInflater.from(frame.context).inflate(R.layout.scar_drive_card, frame, false)
            val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
            val params = when (frame) {
                is ConstraintLayout -> ConstraintLayout.LayoutParams(width(res, 2 * sides(res)), wrap).apply {
                    topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                    startToStart = ConstraintLayout.LayoutParams.PARENT_ID
                    endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
                    // Clear of the next turn at the start side.
                    marginStart = (NEXT_TURN_DP * res.displayMetrics.density).toInt()
                    marginEnd = res.getDimensionPixelSize(R.dimen.scar_space_2)
                    topMargin = res.getDimensionPixelSize(R.dimen.action_bar_extended_height)
                    if (res.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                        topMargin = res.getDimensionPixelSize(R.dimen.nav_street_height) +
                            res.getDimensionPixelSize(R.dimen.scar_space_1)
                        // Between the menu at the start and the round buttons at the end.
                        marginEnd = (BUTTONS_DP * res.displayMetrics.density).toInt()
                        horizontalBias = 1f
                    }
                    width = min(width, res.displayMetrics.widthPixels - marginStart - marginEnd)
                }

                is RelativeLayout -> RelativeLayout.LayoutParams(width(res, sides(res)), wrap).apply {
                    addRule(RelativeLayout.ALIGN_PARENT_START)
                    addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
                    marginStart = res.getDimensionPixelSize(R.dimen.nav_frame_padding)
                    this.bottomMargin = bottomMargin
                }

                else -> return null
            }
            frame.addView(card, params)
            return DriveCardView(activity, card, frame is ConstraintLayout, onShownChanged)
        }

        private const val NEXT_TURN_DP = 104
        private const val BUTTONS_DP = 72

        private fun sides(res: Resources) = res.getDimensionPixelSize(R.dimen.driving_nickname_card_end)

        private fun width(res: Resources, taken: Int) =
            min((300 * res.displayMetrics.density).toInt(), res.displayMetrics.widthPixels - taken)
    }
}

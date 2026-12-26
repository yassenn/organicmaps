package app.scarpirates.fuel

import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton

/** A scrolling page built from a few kinds of rows. The pages are short, so no recycling. */
abstract class FuelPage : Fragment(R.layout.fuel_page) {
  private var list: LinearLayout? = null
  private var progress: ProgressBar? = null

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    list = view.findViewById(R.id.fuel_list)
    progress = view.findViewById(R.id.fuel_progress)
  }

  override fun onDestroyView() {
    list = null
    progress = null
    super.onDestroyView()
  }

  protected val hasView: Boolean get() = list != null

  protected fun clear() {
    list?.removeAllViews()
  }

  protected fun busy(isBusy: Boolean) {
    progress?.visibility = if (isBusy) View.VISIBLE else View.INVISIBLE
  }

  protected fun header(text: CharSequence) {
    val parent = list ?: return
    val view = LayoutInflater.from(parent.context).inflate(R.layout.fuel_header, parent, false) as TextView
    view.text = text
    parent.addView(view)
  }

  protected fun note(text: CharSequence) {
    val parent = list ?: return
    val view = LayoutInflater.from(parent.context).inflate(R.layout.fuel_note, parent, false) as TextView
    view.text = text
    parent.addView(view)
  }

  protected fun button(text: CharSequence, onClick: () -> Unit) {
    val parent = list ?: return
    val view = LayoutInflater.from(parent.context).inflate(R.layout.fuel_button, parent, false)
    val button = view.findViewById<MaterialButton>(R.id.fuel_button)
    button.text = text
    button.setOnClickListener { onClick() }
    parent.addView(view)
  }

  /** Adds a row and returns its subtitle view, so a page can change that text without a rebuild. */
  protected fun row(title: CharSequence, subtitle: CharSequence?, note: CharSequence?, value: CharSequence?, onClick: (() -> Unit)?): TextView? {
    val parent = list ?: return null
    val view = LayoutInflater.from(parent.context).inflate(R.layout.fuel_row, parent, false)
    view.findViewById<TextView>(R.id.fuel_row_title).text = title
    setOrHide(view.findViewById(R.id.fuel_row_subtitle), subtitle)
    setOrHide(view.findViewById(R.id.fuel_row_note), note)
    setOrHide(view.findViewById(R.id.fuel_row_value), value)
    if (onClick != null) view.setOnClickListener { onClick() } else view.isClickable = false
    parent.addView(view)
    return view.findViewById(R.id.fuel_row_subtitle)
  }

  /** A text action in the toolbar of the hosting activity. */
  protected fun toolbarAction(title: Int, onClick: () -> Unit) {
    val toolbar = (activity as? FuelActivity)?.toolbar() ?: return
    toolbar.menu.add(title).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
    val wanted = getString(title)
    val earlier = toolbarActions
    toolbarActions = { item -> if (item.title == wanted) { onClick(); true } else earlier(item) }
    toolbar.setOnMenuItemClickListener { item -> toolbarActions(item) }
  }

  private var toolbarActions: (MenuItem) -> Boolean = { false }

  private fun setOrHide(view: TextView, text: CharSequence?) {
    if (text.isNullOrEmpty()) view.visibility = View.GONE
    else {
      view.visibility = View.VISIBLE
      view.text = text
    }
  }
}

package com.bananacomp.hash3robotclicker

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.snackbar.Snackbar

object WorkspaceUi {
    fun insets(root: View) {
        val left = root.paddingLeft
        val top = root.paddingTop
        val right = root.paddingRight
        val bottom = root.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(left + bars.left, top + bars.top, right + bars.right, bottom + maxOf(bars.bottom, ime.bottom))
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    fun message(root: View, text: String) {
        Snackbar.make(root, text, Snackbar.LENGTH_LONG).show()
    }

    fun card(activity: Activity, parent: LinearLayout, title: String, body: String, status: String, icon: Int, action: String, click: () -> Unit): View {
        val card = activity.layoutInflater.inflate(R.layout.item_workspace_card, parent, false)
        card.findViewById<TextView>(R.id.workspace_card_title).text = title
        card.findViewById<TextView>(R.id.workspace_card_body).text = body
        card.findViewById<TextView>(R.id.workspace_card_status).text = status
        card.findViewById<android.widget.ImageView>(R.id.workspace_card_icon).setImageResource(icon)
        card.findViewById<MaterialButton>(R.id.workspace_card_action).apply {
            text = action
            contentDescription = activity.getString(R.string.workspace_action_description, action, title)
            setOnClickListener { click() }
        }
        parent.addView(card)
        return card
    }

    @Suppress("DEPRECATION")
    fun launch(activity: Activity, root: View, shortcut: AppShortcutEntity) {
        try {
            val component = ComponentName(shortcut.packageName, shortcut.activityName)
            val info = activity.packageManager.getActivityInfo(component, 0)
            require(info.exported && info.enabled && info.applicationInfo.enabled)
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(shortcut.packageName)
            require(activity.packageManager.queryIntentActivities(launcher, 0).any {
                it.activityInfo.name == shortcut.activityName && it.activityInfo.packageName == shortcut.packageName
            })
            activity.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(component))
        } catch (_: Exception) {
            message(root, activity.getString(R.string.shortcut_launch_error))
        }
    }
}

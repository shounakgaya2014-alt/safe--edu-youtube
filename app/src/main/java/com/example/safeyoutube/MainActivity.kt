package com.example.safeyoutube

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("safe_edu_prefs", Context.MODE_PRIVATE)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }

        val titleText = TextView(this).apply {
            text = "SafeEdu YouTube Guard"
            textSize = 22f
            setPadding(0, 0, 0, 24)
        }
        val apiLabel = TextView(this).apply {
            text = "1. Gemini API Key (from Google AI Studio):"
        }
        val apiInput = EditText(this).apply {
            hint = "Paste AIzaSy... key here"
            setText(prefs.getString("gemini_api_key", ""))
        }
        val channelsLabel = TextView(this).apply {
            text = "2. Approved Channel Names (comma-separated):"
            setPadding(0, 24, 0, 0)
        }
        val channelsInput = EditText(this).apply {
            hint = "khan academy, crashcourse"
            setText(
                prefs.getString(
                    "approved_channels",
                    "khan academy, crashcourse, kurzgesagt – in a nutshell, national geographic kids"
                )
            )
        }
        val saveButton = Button(this).apply {
            text = "Save Settings"
            setOnClickListener {
                prefs.edit()
                    .putString("gemini_api_key", apiInput.text.toString().trim())
                    .putString("approved_channels", channelsInput.text.toString().trim())
                    .apply()
                Toast.makeText(this@MainActivity, "Settings Saved!", Toast.LENGTH_SHORT).show()
            }
        }
        val enableButton = Button(this).apply {
            text = "Open Accessibility Settings to Enable Guard"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        layout.addView(titleText)
        layout.addView(apiLabel)
        layout.addView(apiInput)
        layout.addView(channelsLabel)
        layout.addView(channelsInput)
        layout.addView(saveButton)
        layout.addView(enableButton)
        setContentView(layout)
    }
}

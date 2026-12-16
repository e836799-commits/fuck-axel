package com.amigos.bingobot

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val reqCapture = 1001
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        root.addView(TextView(this).apply { text = "Bingo Bot"; textSize = 28f })
        root.addView(TextView(this).apply {
            text = "\n1) Activa el servicio de accesibilidad (para poder pulsar).\n" +
                "2) Pulsa Iniciar y acepta la captura de TODA la pantalla.\n" +
                "3) Abre el juego. Para parar: botón Parar o la notificación.\n"
            textSize = 16f
        })
        status = TextView(this).apply { textSize = 16f }
        root.addView(status)

        root.addView(button("1. Abrir ajustes de accesibilidad") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(button("2. Iniciar bot") {
            if (TapService.instance == null) {
                Toast.makeText(this, "Primero activa la accesibilidad (paso 1)", Toast.LENGTH_LONG).show()
            } else {
                val mpm = getSystemService(MediaProjectionManager::class.java)
                @Suppress("DEPRECATION")
                startActivityForResult(mpm.createScreenCaptureIntent(), reqCapture)
            }
        })
        root.addView(button("Parar bot") {
            startService(Intent(this, ProjectionService::class.java).setAction(ProjectionService.ACTION_STOP))
            refresh()
        })

        setContentView(ScrollView(this).apply { addView(root) })

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private fun button(label: String, onClick: () -> Unit): View =
        Button(this).apply {
            text = label
            setOnClickListener { onClick() }
        }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val acc = if (TapService.instance != null) "✅ activada" else "❌ sin activar"
        val bot = if (ProjectionService.running) "✅ funcionando" else "⏸ parado"
        status.text = "Accesibilidad: $acc\nBot: $bot\n"
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == reqCapture && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, ProjectionService::class.java)
                .putExtra("code", resultCode)
                .putExtra("data", data)
            startForegroundService(i)
            Toast.makeText(this, "Bot activo. Abre el juego.", Toast.LENGTH_LONG).show()
            window.decorView.postDelayed({ refresh() }, 600)
        }
    }
}

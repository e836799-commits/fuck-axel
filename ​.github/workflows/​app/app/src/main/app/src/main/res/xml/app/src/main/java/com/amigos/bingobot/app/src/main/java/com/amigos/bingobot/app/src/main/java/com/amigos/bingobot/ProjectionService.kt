package com.amigos.bingobot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.view.WindowManager
import kotlin.math.abs

/**
 * Captura la pantalla, y en cada fotograma nuevo mira si hay una bola azul completa
 * cuyo número esté en una de las 4 opciones. Si es así, pulsa esa opción al instante.
 * Los números que se pueden ajustar están en el companion object.
 */
class ProjectionService : Service() {

    companion object {
        @Volatile var running = false
        const val ACTION_STOP = "com.amigos.bingobot.STOP"
        private const val CHANNEL = "bingobot"

        // ---- Ajustes (toca esto si falla o se pierde bolas) ----
        const val SCALE = 2                 // la captura se reduce a 1/SCALE
        const val MATCH_MAX = 0.14f         // distancia máxima para dar un número por igual (sube = más permisivo)
        const val MARGIN = 0.05f            // el mejor candidato debe ganar al segundo por esto
        const val CONFIRM_FRAMES = 2        // fotogramas seguidos viendo lo mismo antes de pulsar (1 = más rápido)
        const val TAP_MS = 25L              // duración de la pulsación
        const val CARD_COOLDOWN_MS = 280L   // tras pulsar una opción, no se vuelve a pulsar esa un rato
    }

    private var projection: MediaProjection? = null
    private var callback: MediaProjection.Callback? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    private var screenW = 0
    private var screenH = 0

    // estado del bot
    private var pendCardX = -1
    private var pendCardY = -1
    private var pendBallX = -1
    private var pendCount = 0
    private var lastClickX = -1000
    private var lastClickY = -1000
    private var lastClickAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY

        val code = intent?.getIntExtra("code", 0) ?: 0
        val data = readData(intent)
        if (code == 0 || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForegroundNow()
            startCapture(code, data)
        } catch (e: Exception) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun readData(intent: Intent?): Intent? {
        if (intent == null) return null
        return if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra("data", Intent::class.java)
        } else {
            intent.getParcelableExtra<Intent>("data")
        }
    }

    private fun startForegroundNow() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Bingo Bot", NotificationManager.IMPORTANCE_LOW)
        )
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, ProjectionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("Bingo Bot activo")
            .setContentText("Pulsa las opciones que coinciden. Toca para parar.")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(stopIntent)
            .addAction(Notification.Action.Builder(null, "Parar", stopIntent).build())
            .setOngoing(true)
            .build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    private fun startCapture(code: Int, data: Intent) {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = mpm.getMediaProjection(code, data)
        projection = mp

        val t = HandlerThread("bingobot")
        t.start()
        thread = t
        val h = Handler(t.looper)
        handler = h

        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }
        callback = cb
        mp.registerCallback(cb, h) // obligatorio en Android 14+ antes de crear el display

        val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        screenW = bounds.width()
        screenH = bounds.height()
        val cw = screenW / SCALE
        val ch = screenH / SCALE

        val ir = ImageReader.newInstance(cw, ch, PixelFormat.RGBA_8888, 2)
        reader = ir
        running = true
        // Se procesa en cuanto llega cada fotograma (sin esperas)
        ir.setOnImageAvailableListener({ r -> onFrame(r) }, h)
        display = mp.createVirtualDisplay(
            "bingobot", cw, ch, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, ir.surface, null, h
        )
    }

    private fun onFrame(r: ImageReader) {
        if (!running) return
        val img = r.acquireLatestImage() ?: return
        try {
            val plane = img.planes[0]
            val frame = BingoDetector.analyze(
                plane.buffer, img.width, img.height, plane.rowStride, plane.pixelStride
            )
            decide(frame, SystemClock.uptimeMillis())
        } catch (e: Exception) {
            // se ignora un fotograma malo
        } finally {
            img.close()
        }
    }

    private fun decide(f: Frame, now: Long) {
        var bestBallX = Int.MAX_VALUE
        var bestCardX = -1
        var bestCardY = -1

        for (b in f.balls) {
            var d1 = 99f
            var d2 = 99f
            var k1 = -1
            for ((k, c) in f.cards.withIndex()) {
                val g = c.glyphs ?: continue
                val d = BingoDetector.dist(b.glyphs, g)
                if (d < d1) {
                    d2 = d1; d1 = d; k1 = k
                } else if (d < d2) {
                    d2 = d
                }
            }
            if (k1 < 0 || d1 > MATCH_MAX || d2 - d1 < MARGIN) continue
            val card = f.cards[k1]
            // esa opción se acaba de pulsar: espera a que cambie de número
            if (abs(card.cx - lastClickX) < 40 && abs(card.cy - lastClickY) < 40 &&
                now - lastClickAt < CARD_COOLDOWN_MS
            ) continue
            // si hay varias, la bola más a la izquierda es la que antes se va
            if (b.cx < bestBallX) {
                bestBallX = b.cx
                bestCardX = card.cx
                bestCardY = card.cy
            }
        }

        if (bestCardX < 0) {
            pendCount = 0
            return
        }

        // confirmar en fotogramas seguidos (evita pulsar con números a medio dibujar)
        if (pendCount > 0 && abs(bestCardX - pendCardX) < 30 && abs(bestCardY - pendCardY) < 30 &&
            abs(bestBallX - pendBallX) < 70
        ) {
            pendCount++
        } else {
            pendCount = 1
        }
        pendCardX = bestCardX
        pendCardY = bestCardY
        pendBallX = bestBallX
        if (pendCount < CONFIRM_FRAMES) return

        val inst = TapService.instance ?: return
        if (TapService.isBusy(now)) return

        inst.tap(
            (bestCardX * SCALE).coerceIn(1, screenW - 2).toFloat(),
            (bestCardY * SCALE).coerceIn(1, screenH - 2).toFloat(),
            TAP_MS
        )
        lastClickX = bestCardX
        lastClickY = bestCardY
        lastClickAt = now
        pendCount = 0
    }

    override fun onDestroy() {
        running = false
        reader?.setOnImageAvailableListener(null, null)
        handler?.removeCallbacksAndMessages(null)
        display?.release()
        reader?.close()
        callback?.let { projection?.unregisterCallback(it) }
        projection?.stop()
        thread?.quitSafely()
        display = null; reader = null; projection = null; thread = null; handler = null
        super.onDestroy()
    }
}

package com.ridelink.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.ridelink.shared.BluetoothLineSession
import com.ridelink.shared.RideLinkConstants
import com.ridelink.shared.RideLinkPacket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class DisplayBtServerService : Service() {

    companion object {
        private const val CHANNEL_ID = "ridelink_display_bt"
        private const val NOTIF_ID = 1001
        private const val EXTRA_ACTION = "extra_remote_action"

        @Volatile
        private var activeSession: BluetoothLineSession? = null

        fun sendRemoteAction(context: Context, action: String) {
            val intent = Intent(context, DisplayBtServerService::class.java).apply {
                putExtra(EXTRA_ACTION, action)
            }
            context.startService(intent)
        }
    }

    private val running = AtomicBoolean(false)
    private var serverSocket: BluetoothServerSocket? = null
    private var workerThread: Thread? = null
    private val sendExecutor = Executors.newSingleThreadExecutor()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val notif = buildNotification("Waiting for Companion over Bluetooth")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
        startServerLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.getStringExtra(EXTRA_ACTION)
        if (!action.isNullOrBlank()) {
            sendExecutor.execute {
                try {
                    activeSession?.send(RideLinkPacket.RemoteAction(action))
                } catch (_: Exception) {
                }
            }
        }
        if (!running.get()) {
            startServerLoop()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        activeSession?.closeQuietly()
        activeSession = null
        workerThread?.interrupt()
        sendExecutor.shutdownNow()
        super.onDestroy()
    }

    @SuppressLint("MissingPermission")
    private fun startServerLoop() {
        if (!running.compareAndSet(false, true)) return
        workerThread = Thread {
            val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter: BluetoothAdapter? = btManager?.adapter
            if (adapter == null) {
                DisplayRepository.setBtStatus(false, "NO BT ADAPTER")
                running.set(false)
                return@Thread
            }

            while (running.get()) {
                try {
                    if (!adapter.isEnabled) {
                        DisplayRepository.setBtStatus(false, "BT OFF")
                        Thread.sleep(2000)
                        continue
                    }

                    DisplayRepository.setBtStatus(false, "WAITING BT")
                    updateNotification("Waiting for Companion over Bluetooth")

                    val srv = adapter.listenUsingRfcommWithServiceRecord(
                        RideLinkConstants.SERVICE_NAME,
                        RideLinkConstants.SPP_UUID
                    )
                    serverSocket = srv

                    val socket = srv.accept()
                    try {
                        srv.close()
                    } catch (_: Exception) {
                    }
                    serverSocket = null

                    val remoteName = try {
                        socket.remoteDevice.name ?: socket.remoteDevice.address
                    } catch (_: Exception) {
                        "Companion"
                    }

                    val session = BluetoothLineSession(socket)
                    activeSession = session
                    DisplayRepository.setBtStatus(true, "BT: $remoteName")
                    updateNotification("Connected: $remoteName")

                    session.readLoop { packet ->
                        if (packet is RideLinkPacket.RemoteAction && packet.action == RideLinkConstants.ACTION_PING) {
                            sendExecutor.execute {
                                try {
                                    session.send(RideLinkPacket.RemoteAction(RideLinkConstants.ACTION_PONG))
                                } catch (_: Exception) {
                                }
                            }
                        } else {
                            DisplayRepository.onPacket(packet)
                        }
                    }
                } catch (_: Exception) {
                    if (running.get()) {
                        try {
                            Thread.sleep(1500)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                } finally {
                    activeSession?.closeQuietly()
                    activeSession = null
                    DisplayRepository.setBtStatus(false, "WAITING BT")
                }
            }
        }.apply {
            name = "RideLinkBtServer"
            start()
        }
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "RideLink Display Bluetooth",
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainDisplayActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("RideLink Display")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }
}

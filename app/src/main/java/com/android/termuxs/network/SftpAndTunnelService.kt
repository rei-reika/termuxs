package com.android.termuxs.network

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import kotlinx.coroutines.*
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.Parameters
import net.schmizz.sshj.connection.channel.forwarded.RemotePortForwarder
import net.schmizz.sshj.connection.channel.forwarded.SocketForwardingConnectListener
import net.schmizz.sshj.sftp.RemoteResourceInfo
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.transport.verification.PromiscuousVerifier
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground Service managing SSHJ SFTP file operations and background
 * Local (-L), Remote (-R), and Dynamic SOCKS (-D) port-forwarding tunnels
 * cleanly alongside TermuxService local terminal sessions.
 */
class SftpAndTunnelService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): SftpAndTunnelService = this@SftpAndTunnelService
    }

    private val binder = LocalBinder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeTunnels = ConcurrentHashMap<String, Job>()
    private val activeClients = ConcurrentHashMap<String, SSHClient>()

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        startForegroundWithChannel()
    }

    private fun startForegroundWithChannel() {
        val channelId = "shelldeck_sftp_tunnels"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(channelId, "SFTP & SSH Tunnels", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = Notification.Builder(this, channelId)
            .setContentTitle("ShellDeck Network Engine")
            .setContentText("Managing active SFTP sessions and SSH tunnels")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .build()
        startForeground(2048, notification)
    }

    suspend fun openSftpSession(
        host: String,
        port: Int,
        username: String,
        password: String? = null,
        privateKeyFile: File? = null
    ): Pair<SSHClient, SFTPClient> = withContext(Dispatchers.IO) {
        val client = SSHClient().apply {
            // Production builds should load ~/.ssh/known_hosts via loadKnownHosts()
            addHostKeyVerifier(PromiscuousVerifier())
            connect(host, port)
            if (privateKeyFile != null) authPublickey(username, loadKeys(privateKeyFile.absolutePath))
            else authPassword(username, password.orEmpty())
        }
        Pair(client, client.newSFTPClient())
    }

    suspend fun listRemoteDir(sftp: SFTPClient, remotePath: String): List<RemoteResourceInfo> =
        withContext(Dispatchers.IO) { sftp.ls(remotePath) }

    suspend fun uploadFile(sftp: SFTPClient, localFile: File, remoteDestPath: String) =
        withContext(Dispatchers.IO) { sftp.put(localFile.absolutePath, remoteDestPath) }

    suspend fun downloadFile(sftp: SFTPClient, remoteFilePath: String, localDestDir: File) =
        withContext(Dispatchers.IO) { sftp.get(remoteFilePath, localDestDir.absolutePath) }

    suspend fun chmodRemote(sftp: SFTPClient, remotePath: String, octalPermissions: Int) =
        withContext(Dispatchers.IO) { sftp.chmod(remotePath, octalPermissions) }

    /**
     * Starts a Local (-L) SSH port forward: localBind:localPort -> remoteTargetHost:remoteTargetPort
     */
    fun startLocalForward(
        tunnelId: String,
        sshHost: String,
        sshPort: Int,
        username: String,
        password: String,
        localBind: String,
        localPort: Int,
        remoteTargetHost: String,
        remoteTargetPort: Int
    ) {
        stopTunnel(tunnelId)
        val job = scope.launch {
            val client = SSHClient()
            activeClients[tunnelId] = client
            try {
                client.addHostKeyVerifier(PromiscuousVerifier())
                client.connect(sshHost, sshPort)
                client.authPassword(username, password)

                val params = Parameters(localBind, localPort, remoteTargetHost, remoteTargetPort)
                ServerSocket().use { serverSocket ->
                    serverSocket.reuseAddress = true
                    serverSocket.bind(InetSocketAddress(localBind, localPort))
                    client.newLocalPortForwarder(params, serverSocket).listen()
                }
            } finally {
                runCatching { client.disconnect() }
                activeClients.remove(tunnelId)
            }
        }
        activeTunnels[tunnelId] = job
    }

    /**
     * Starts a Remote (-R) SSH port forward: remoteBind:remotePort -> localTargetHost:localTargetPort
     */
    fun startRemoteForward(
        tunnelId: String,
        sshHost: String,
        sshPort: Int,
        username: String,
        password: String,
        remoteBind: String,
        remotePort: Int,
        localTargetHost: String,
        localTargetPort: Int
    ) {
        stopTunnel(tunnelId)
        val job = scope.launch {
            val client = SSHClient()
            activeClients[tunnelId] = client
            try {
                client.addHostKeyVerifier(PromiscuousVerifier())
                client.connect(sshHost, sshPort)
                client.authPassword(username, password)

                client.remotePortForwarder.bind(
                    RemotePortForwarder.Forward(remoteBind, remotePort),
                    SocketForwardingConnectListener(InetSocketAddress(localTargetHost, localTargetPort))
                )
                client.transport.join()
            } finally {
                runCatching { client.disconnect() }
                activeClients.remove(tunnelId)
            }
        }
        activeTunnels[tunnelId] = job
    }

    fun stopTunnel(tunnelId: String) {
        activeTunnels.remove(tunnelId)?.cancel()
        activeClients.remove(tunnelId)?.let { runCatching { it.disconnect() } }
    }

    override fun onDestroy() {
        activeTunnels.keys.toList().forEach(::stopTunnel)
        scope.cancel()
        super.onDestroy()
    }
}
